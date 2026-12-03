package com.mjos.study;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.TaskScheduleService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** 진도·오답·간격 반복 복습(하루 상한 + 미루기/건너뛰기)·시험 일정. */
@Service
public class StudyService {

    public record Subject(long id, String name, LocalDate examDate, LocalDate registrationDeadline, int dailyGoalMin) {}

    public record Review(long id, long wrongAnswerId, String subject, String question, String note, int stage, LocalDate dueDate) {}

    private final JdbcClient jdbc;
    private final MjosProperties props;
    private final TaskScheduleService tasks;

    public StudyService(JdbcClient jdbc, MjosProperties props, TaskScheduleService tasks) {
        this.jdbc = jdbc;
        this.props = props;
        this.tasks = tasks;
    }

    private LocalDate today() {
        return LocalDate.now(props.zoneId());
    }

    @Transactional
    public long upsertSubject(String name, LocalDate examDate, LocalDate registrationDeadline, int dailyGoalMin) {
        long id = jdbc.sql("""
                insert into study_subjects(name, exam_date, registration_deadline, daily_goal_min) values (?,?,?,?)
                on conflict (name) do update set exam_date=excluded.exam_date,
                  registration_deadline=excluded.registration_deadline, daily_goal_min=excluded.daily_goal_min
                returning id""").params(name, examDate, registrationDeadline, dailyGoalMin).query(Long.class).single();
        if (examDate != null) tasks.upsertForRef(Domain.STUDY, "EXAM", id, name + " 시험", null, null, examDate, 1);
        if (registrationDeadline != null) tasks.upsertForRef(Domain.STUDY, "EXAM_REG", id, name + " 접수 마감", null, null, registrationDeadline, 1);
        return id;
    }

    public void addUnits(long subjectId, List<String> names) {
        int order = jdbc.sql("select coalesce(max(sort_order),0) from study_units where subject_id=?").param(subjectId).query(Integer.class).single();
        for (String n : names) {
            jdbc.sql("insert into study_units(subject_id, name, sort_order) values (?,?,?)").params(subjectId, n, ++order).update();
        }
    }

    public List<Subject> subjects() {
        return jdbc.sql("select id, name, exam_date, registration_deadline, daily_goal_min from study_subjects where active order by id")
                .query(Subject.class).list();
    }

    public Subject subject(String keyword) {
        return jdbc.sql("select id, name, exam_date, registration_deadline, daily_goal_min from study_subjects where active and name ilike ? order by id limit 1")
                .param("%" + keyword + "%").query(Subject.class).optional()
                .orElseThrow(() -> new BusinessException("과목을 찾을 수 없음: " + keyword + " (등록된 과목: "
                        + String.join(", ", subjects().stream().map(Subject::name).toList()) + ")"));
    }

    public Subject subjectById(long id) {
        return jdbc.sql("select id, name, exam_date, registration_deadline, daily_goal_min from study_subjects where id=?")
                .param(id).query(Subject.class).optional().orElseThrow(() -> new BusinessException("과목 없음"));
    }

    public String logById(long subjectId, int minutes) {
        return log(subjectById(subjectId).name(), minutes, null);
    }

    public String addWrongById(long subjectId, String question, String note) {
        return addWrong(subjectById(subjectId).name(), question, note);
    }

    public String log(String subjectKeyword, int minutes, String note) {
        Subject s = subject(subjectKeyword);
        jdbc.sql("insert into study_logs(subject_id, log_date, minutes, note) values (?,?,?,?)").params(s.id(), today(), minutes, note).update();
        int todayTotal = minutesOn(today());
        return "📚 " + s.name() + " " + minutes + "분 기록 · 오늘 합계 " + todayTotal + "분 / 목표 " + dailyGoal() + "분";
    }

    public int minutesOn(LocalDate d) {
        return jdbc.sql("select coalesce(sum(minutes),0) from study_logs where log_date=?").param(d).query(Integer.class).single();
    }

    public int dailyGoal() {
        return subjects().stream().mapToInt(Subject::dailyGoalMin).sum();
    }

    public String completeUnit(String subjectKeyword, String unitKeyword) {
        Subject s = subject(subjectKeyword);
        int n = jdbc.sql("update study_units set done=true, done_at=now() where subject_id=? and name ilike ? and not done")
                .params(s.id(), "%" + unitKeyword + "%").update();
        if (n == 0) throw new BusinessException("완료할 단원이 없음: " + unitKeyword);
        return "✅ " + s.name() + " 단원 완료 (" + progress(s.id()) + ")";
    }

    private String progress(long subjectId) {
        var r = jdbc.sql("select count(*) filter (where done), count(*) from study_units where subject_id=?").param(subjectId)
                .query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
        return r[1] == 0 ? "단원 미등록" : r[0] + "/" + r[1] + " 단원, " + (r[0] * 100 / r[1]) + "%";
    }

    /** 오답 등록 → 1일 후 첫 복습 예약 */
    @Transactional
    public String addWrong(String subjectKeyword, String question, String note) {
        Subject s = subject(subjectKeyword);
        long wid = jdbc.sql("insert into wrong_answers(subject_id, question, note) values (?,?,?) returning id")
                .params(s.id(), question, note).query(Long.class).single();
        LocalDate due = today().plusDays(intervals().get(0));
        jdbc.sql("insert into review_items(wrong_answer_id, stage, due_date) values (?,0,?)").params(wid, due).update();
        return "📝 " + s.name() + " 오답 #" + wid + " 등록 · 첫 복습 " + due;
    }

    private List<Integer> intervals() {
        var l = props.study().intervals();
        return l == null || l.isEmpty() ? List.of(1, 3, 7) : l;
    }

    /** 오늘 복습 목록 — 하루 상한(cap)까지만. 밀린 것부터. */
    public List<Review> todayReviews() {
        return jdbc.sql("""
                select r.id, r.wrong_answer_id, s.name as subject, w.question, w.note, r.stage, r.due_date
                from review_items r join wrong_answers w on w.id = r.wrong_answer_id join study_subjects s on s.id = w.subject_id
                where r.status = 'PENDING' and r.due_date <= ? order by r.due_date, r.id limit ?""")
                .params(today(), props.study().dailyReviewCap()).query(Review.class).list();
    }

    public long backlog() {
        return jdbc.sql("select count(*) from review_items where status='PENDING' and due_date <= ?").param(today()).query(Long.class).single();
    }

    /** 완료 → 다음 간격으로. 마지막 단계면 졸업. */
    public String reviewDone(long reviewId) {
        Review r = review(reviewId);
        var iv = intervals();
        int next = r.stage() + 1;
        if (next >= iv.size()) {
            jdbc.sql("update review_items set status='DONE', updated_at=now() where id=?").param(reviewId).update();
            return "🎓 복습 완료 — 이 오답은 졸업했어요!";
        }
        LocalDate due = today().plusDays(iv.get(next));
        jdbc.sql("update review_items set stage=?, due_date=?, updated_at=now() where id=?").params(next, due, reviewId).update();
        return "✅ 복습 완료 · 다음 복습 " + due + " (" + ChronoUnit.DAYS.between(today(), due) + "일 후)";
    }

    public String reviewSnooze(long reviewId) {
        review(reviewId);
        jdbc.sql("update review_items set due_date=?, updated_at=now() where id=?").params(today().plusDays(1), reviewId).update();
        return "⏰ 내일로 미뤘어요";
    }

    public String reviewSkip(long reviewId) {
        review(reviewId);
        jdbc.sql("update review_items set status='SKIPPED', updated_at=now() where id=?").param(reviewId).update();
        return "⏭ 이 오답은 더 이상 복습하지 않아요";
    }

    public String wrongNote(long wrongAnswerId) {
        return jdbc.sql("select coalesce(note, '(메모 없음)') from wrong_answers where id=?").param(wrongAnswerId)
                .query(String.class).optional().orElse("(삭제된 오답)");
    }

    /** 아직 처리하지 않은 복습 카드 (이미 처리했으면 BusinessException) */
    public Review pendingReview(long id) {
        return review(id);
    }

    /** 오늘(또는 밀린) 복습만 처리 가능: 완료·미루기 후에는 due_date 가 미래가 되므로 같은 버튼을 다시 눌러도 거부된다. */
    private Review review(long id) {
        return jdbc.sql("""
                select r.id, r.wrong_answer_id, s.name as subject, w.question, w.note, r.stage, r.due_date
                from review_items r join wrong_answers w on w.id = r.wrong_answer_id join study_subjects s on s.id = w.subject_id
                where r.id = ? and r.status = 'PENDING' and r.due_date <= ?""").params(id, today()).query(Review.class).optional()
                .orElseThrow(() -> new BusinessException("이미 처리된 복습입니다"));
    }

    public String planText() {
        var subjects = subjects();
        if (subjects.isEmpty()) return "📚 등록된 과목이 없습니다. README의 '공부 과목 등록'을 참고하세요.";
        StringBuilder sb = new StringBuilder("📚 오늘의 공부 (목표 " + dailyGoal() + "분, 기록 " + minutesOn(today()) + "분)\n");
        for (Subject s : subjects) {
            sb.append("\n- ").append(s.name()).append(" ").append(s.dailyGoalMin()).append("분 · ").append(progress(s.id()));
            if (s.examDate() != null) sb.append(" · 시험 D-").append(ChronoUnit.DAYS.between(today(), s.examDate()));
            String next = jdbc.sql("select name from study_units where subject_id=? and not done order by sort_order limit 1")
                    .param(s.id()).query(String.class).optional().orElse(null);
            if (next != null) sb.append("\n   다음 단원: ").append(next);
        }
        long backlog = backlog();
        int cap = props.study().dailyReviewCap();
        sb.append("\n\n복습 ").append(Math.min(backlog, cap)).append("개 (상한 ").append(cap).append(")");
        if (backlog > cap) sb.append(" · 밀린 복습 ").append(backlog - cap).append("개는 내일 이후로");
        return sb.toString();
    }
}
