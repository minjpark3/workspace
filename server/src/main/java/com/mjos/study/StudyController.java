package com.mjos.study;

import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/study")
public class StudyController {

    private final StudyService study;

    public StudyController(StudyService study) {
        this.study = study;
    }

    public record SubjectReq(String name, LocalDate examDate, LocalDate registrationDeadline, Integer dailyGoalMin, List<String> units) {}

    @PostMapping("/subjects")
    public Map<String, Long> subject(@RequestBody SubjectReq req) {
        long id = study.upsertSubject(req.name(), req.examDate(), req.registrationDeadline(),
                req.dailyGoalMin() == null ? 60 : req.dailyGoalMin());
        if (req.units() != null && !req.units().isEmpty()) study.addUnits(id, req.units());
        return Map.of("id", id);
    }

    @GetMapping("/subjects")
    public List<StudyService.Subject> subjects() {
        return study.subjects();
    }
}
