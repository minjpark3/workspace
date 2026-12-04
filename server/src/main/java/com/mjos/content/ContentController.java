package com.mjos.content;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 콘텐츠 영상 API (웹앱용).
 *  GET  /api/content                              목록 · 설정 · 이번 주 올린 수      PUT /api/content/settings
 *  POST /api/content/videos                       새 영상(아이디어)                  PUT/DELETE /api/content/videos/{id}
 *  POST /api/content/videos/{id}/stage {stage}    IDEA / SHOOT / EDIT
 *  PUT  /api/content/videos/{id}/subtitles {text} 자막 붙여넣기
 *  GET  …/{id}/prompt                             AI 요청문      POST …/{id}/answer {text}  AI 답 넣기
 *  PUT  …/{id}/outputs/{kind}                     켜기·끄기, 제목·설명·태그 (LONG / SHORTS / REELS)
 *  POST …/{id}/outputs/{kind}/posted {url?}       올림 표시      DELETE 같은 주소 = 올림 취소
 *  PUT  …/{id}/outputs/{kind}/stats               조회수·좋아요·댓글
 */
@RestController
@RequestMapping("/api/content")
public class ContentController {

    public record Text(String text) {}

    public record Stage(String stage) {}

    public record Url(String url) {}

    private final VideoService videos;
    private final ContentPrompt prompt;
    private final ContentAnswer answer;

    public ContentController(VideoService videos, ContentPrompt prompt, ContentAnswer answer) {
        this.videos = videos;
        this.prompt = prompt;
        this.answer = answer;
    }

    @GetMapping
    public VideoService.State state() {
        return videos.state();
    }

    @PutMapping("/settings")
    public VideoService.Settings settings(@RequestBody VideoService.Settings s) {
        return videos.saveSettings(s);
    }

    @PostMapping("/videos")
    public VideoService.Video create(@RequestBody VideoService.Input in) {
        return videos.create(in);
    }

    @GetMapping("/videos/{id}")
    public VideoService.Video get(@PathVariable long id) {
        return videos.get(id);
    }

    @PutMapping("/videos/{id}")
    public VideoService.Video update(@PathVariable long id, @RequestBody VideoService.Input in) {
        return videos.update(id, in);
    }

    @DeleteMapping("/videos/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        videos.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/videos/{id}/stage")
    public VideoService.Video stage(@PathVariable long id, @RequestBody Stage s) {
        return videos.stage(id, s.stage());
    }

    @PutMapping("/videos/{id}/subtitles")
    public VideoService.Video subtitles(@PathVariable long id, @RequestBody Text t) {
        return videos.subtitles(id, t.text());
    }

    @GetMapping("/videos/{id}/prompt")
    public Map<String, String> prompt(@PathVariable long id) {
        return Map.of("prompt", prompt.build(videos.get(id), videos.settings()));
    }

    @PostMapping("/videos/{id}/answer")
    public VideoService.Video answer(@PathVariable long id, @RequestBody Text t) {
        videos.get(id);
        return videos.applyAi(id, answer.parse(t.text()));
    }

    @PutMapping("/videos/{id}/outputs/{kind}")
    public VideoService.Video output(@PathVariable long id, @PathVariable String kind, @RequestBody VideoService.OutputEdit e) {
        return videos.editOutput(id, kind, e);
    }

    @PostMapping("/videos/{id}/outputs/{kind}/posted")
    public VideoService.Video posted(@PathVariable long id, @PathVariable String kind, @RequestBody(required = false) Url u) {
        return videos.posted(id, kind, u == null ? null : u.url());
    }

    @DeleteMapping("/videos/{id}/outputs/{kind}/posted")
    public VideoService.Video unposted(@PathVariable long id, @PathVariable String kind) {
        return videos.unposted(id, kind);
    }

    @PutMapping("/videos/{id}/outputs/{kind}/stats")
    public VideoService.Video stats(@PathVariable long id, @PathVariable String kind, @RequestBody VideoService.Stats s) {
        return videos.stats(id, kind, s);
    }
}
