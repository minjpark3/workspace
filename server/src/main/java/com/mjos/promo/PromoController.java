package com.mjos.promo;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.interior.SiteClient;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 홍보물 API (웹앱용). AI 는 "요청문 받기(GET …/prompt/…) → 답 넣기(POST …/answer/…)" 두 단계.
 *  GET  /api/promo                              목록·주제 후보·포트폴리오·이번 주 여부
 *  GET  /api/promo/prompt/topics                주제 제안 요청문      POST /api/promo/topics/answer {text}
 *  POST /api/promo/posts {title, projectId?, memo?, ideaId?}         새 홍보물
 *  GET  /api/promo/posts/{id}/prompt/{kind}     points|card|reel|blog|column 요청문
 *  POST /api/promo/posts/{id}/answer/{kind}     {text} AI 답 넣기
 *  PUT  /api/promo/posts/{id}/points            사실 확인 체크      POST …/approve  승인
 *  PUT  /api/promo/posts/{id}/outputs/{format}  고친 내용          POST …/posted {url?} / DELETE …/posted
 *  POST /api/promo/posts/{id}/publish-column    홈페이지 칼럼 게시
 *  GET  /api/promo/posts/{id}/prompt/images/{card|reel}   그림 설명을 모은 이미지 생성 요청문 (Gemini 등)
 *  POST /api/promo/media (files)                직접 찍은 사진·영상·AI 그림 올리기   GET /api/promo/media/{name}
 *  GET  /api/promo/photo?path=/media/...        (선택) 홈페이지 포트폴리오 사진 전달
 */
@RestController
@RequestMapping("/api/promo")
public class PromoController {

    public record Text(String text) {}

    public record Url(String url) {}

    private final PromoService promo;
    private final MediaStore media;

    public PromoController(PromoService promo, MediaStore media) {
        this.promo = promo;
        this.media = media;
    }

    @GetMapping
    public PromoService.State state() {
        return promo.state();
    }

    @GetMapping(value = "/prompt/topics", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> topicsPrompt() {
        return Map.of("prompt", promo.topicsPrompt());
    }

    @PostMapping("/topics/answer")
    public List<PromoService.Idea> topics(@RequestBody Text t) {
        return promo.topicsAnswer(t.text());
    }

    @DeleteMapping("/ideas/{id}")
    public ResponseEntity<Void> dropIdea(@PathVariable long id) {
        promo.dropIdea(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/posts")
    public PromoService.Post create(@RequestBody PromoService.NewPost n) {
        return promo.create(n);
    }

    @GetMapping("/posts/{id}")
    public PromoService.Post get(@PathVariable long id) {
        return promo.get(id);
    }

    @PutMapping("/posts/{id}")
    public PromoService.Post update(@PathVariable long id, @RequestBody PromoService.NewPost n) {
        return promo.update(id, n);
    }

    @DeleteMapping("/posts/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        promo.delete(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/posts/{id}/prompt/{kind}")
    public Map<String, String> prompt(@PathVariable long id, @PathVariable String kind) {
        return Map.of("prompt", promo.prompt(id, kind));
    }

    @PostMapping("/posts/{id}/answer/{kind}")
    public PromoService.Post answer(@PathVariable long id, @PathVariable String kind, @RequestBody Text t) {
        return promo.answer(id, kind, t.text());
    }

    @PutMapping("/posts/{id}/points")
    public PromoService.Post points(@PathVariable long id, @RequestBody List<Point> points) {
        return promo.setPoints(id, points);
    }

    @PostMapping("/posts/{id}/approve")
    public PromoService.Post approve(@PathVariable long id) {
        return promo.approve(id);
    }

    @PutMapping("/posts/{id}/outputs/{format}")
    public PromoService.Post edit(@PathVariable long id, @PathVariable String format, @RequestBody JsonNode content) {
        return promo.editOutput(id, format, content);
    }

    @PostMapping("/posts/{id}/outputs/{format}/posted")
    public PromoService.Post posted(@PathVariable long id, @PathVariable String format, @RequestBody(required = false) Url u) {
        return promo.posted(id, format, u == null ? null : u.url());
    }

    @DeleteMapping("/posts/{id}/outputs/{format}/posted")
    public PromoService.Post unposted(@PathVariable long id, @PathVariable String format) {
        return promo.unposted(id, format);
    }

    @PostMapping("/posts/{id}/publish-column")
    public PromoService.Post publish(@PathVariable long id) {
        return promo.publishColumn(id);
    }

    @GetMapping("/posts/{id}/prompt/images/{format}")
    public Map<String, String> imagesPrompt(@PathVariable long id, @PathVariable String format) {
        return Map.of("prompt", promo.imagesPrompt(id, format));
    }

    /** 직접 찍은 사진·영상, AI 로 만든 그림 올리기 (여러 개) → [{ref:"media:…", kind:"image"|"video"}] */
    @PostMapping(value = "/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public List<MediaStore.Saved> upload(@RequestParam("files") List<MultipartFile> files) {
        return files.stream().map(media::save).toList();
    }

    @GetMapping("/media/{name}")
    public ResponseEntity<Resource> media(@PathVariable String name) {
        return media.load(name)
                .<ResponseEntity<Resource>>map(r -> ResponseEntity.ok().contentType(MediaType.parseMediaType(MediaStore.contentType(name)))
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(30))).body(r))
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/photo")
    public ResponseEntity<byte[]> photo(@RequestParam String path) {
        SiteClient.Image img = promo.photo(path);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(img.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7))).body(img.bytes());
    }
}
