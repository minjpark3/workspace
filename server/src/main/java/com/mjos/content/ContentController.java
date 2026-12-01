package com.mjos.content;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/content")
public class ContentController {

    private final ContentService content;

    public ContentController(ContentService content) {
        this.content = content;
    }

    @GetMapping
    public List<ContentService.Item> pipeline() {
        return content.pipeline();
    }

    public record IdeaReq(String domain, String contentType, String title) {}

    @PostMapping
    public Map<String, Long> create(@RequestBody IdeaReq req) {
        return Map.of("id", content.createIdea(req.domain(), req.contentType(), req.title()));
    }

    public record MetaReq(String transcript, String keyframeNotes) {}

    /** scripts/preprocess-video.sh 가 추출한 자막을 보내면 제목·설명·해시태그·편집 구간을 돌려준다. */
    @PostMapping("/{id}/metadata")
    public Map<String, String> metadata(@PathVariable long id, @RequestBody MetaReq req) {
        return Map.of("result", content.videoMetadata(id, req.transcript(), req.keyframeNotes()));
    }
}
