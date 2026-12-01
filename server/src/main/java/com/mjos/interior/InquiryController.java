package com.mjos.interior;

import com.mjos.core.Notifier;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class InquiryController {

    private final InquiryService inquiries;
    private final Notifier notifier;

    public InquiryController(InquiryService inquiries, Notifier notifier) {
        this.inquiries = inquiries;
        this.notifier = notifier;
    }

    /** n8n: 네이버 톡톡/문의 폼/메일을 파싱해 호출 */
    @PostMapping("/ingest/inquiries")
    public Map<String, Object> ingest(@RequestBody InquiryService.NewInquiry req) {
        long id = inquiries.create(req);
        if (id > 0) {
            notifier.send("🔔 신규 인테리어 문의 (" + req.channel() + ")\n" + inquiries.describe(inquiries.get(id))
                    + "\n\n상태 변경: /lead status " + id + " CONTACTED 메모\n다음 연락: /lead next " + id + " YYYY-MM-DD [HH:MM]");
        }
        return Map.of("id", id, "duplicate", id < 0);
    }

    @GetMapping("/inquiries")
    public List<InquiryService.Inquiry> open() {
        return inquiries.open();
    }
}
