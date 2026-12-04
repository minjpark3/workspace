package com.mjos.interior;

import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;

/**
 * 인테리어 API (웹앱용)
 *  GET    /api/interior/inquiries                    미연락 + 최근 연락 완료 (홈페이지에서 읽음)
 *  POST   /api/interior/inquiries/{id}/contacted     연락 완료 (홈페이지 관리자 화면에도 체크됨)
 *  PUT    /api/interior/inquiries/{id}/check         확인 일정 {"at": "2026-12-05T15:00:00+09:00"}
 *  DELETE /api/interior/inquiries/{id}/check         확인 일정 지우기
 */
@RestController
@RequestMapping("/api/interior")
public class InteriorController {

    public record Check(OffsetDateTime at) {}

    private final InquiryService inquiries;

    public InteriorController(InquiryService inquiries) {
        this.inquiries = inquiries;
    }

    @GetMapping("/inquiries")
    public InquiryService.Inbox inbox() {
        return inquiries.inbox();
    }

    @PostMapping("/inquiries/{id}/contacted")
    public InquiryService.Inbox contacted(@PathVariable long id) {
        inquiries.setContacted(id, true);
        return inquiries.inbox();
    }

    @PutMapping("/inquiries/{id}/check")
    public InquiryService.Inbox check(@PathVariable long id, @RequestBody Check c) {
        inquiries.schedule(id, c.at());
        return inquiries.inbox();
    }

    @DeleteMapping("/inquiries/{id}/check")
    public InquiryService.Inbox clear(@PathVariable long id) {
        inquiries.clearSchedule(id);
        return inquiries.inbox();
    }
}
