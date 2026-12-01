package com.mjos.ai;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 대시보드의 '말로 입력' 상자. 텔레그램과 같은 흐름: 정리 → 확인 → 실행. */
@RestController
@RequestMapping("/api/nl")
public class IntentController {

    private final IntentService intent;

    public IntentController(IntentService intent) {
        this.intent = intent;
    }

    public record Req(String text) {}

    @PostMapping
    public IntentService.Result understand(@RequestBody Req req) {
        return intent.understand(req.text());
    }

    @PostMapping("/{id}/execute")
    public Map<String, String> execute(@PathVariable String id) {
        return Map.of("message", String.join("\n\n", intent.execute(id)));
    }

    @PostMapping("/{id}/discard")
    public Map<String, String> discard(@PathVariable String id) {
        intent.discard(id);
        return Map.of("message", "취소했어요");
    }
}
