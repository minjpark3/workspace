package com.mjos.promo;

import com.mjos.core.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 홍보물에 쓰는 사진·영상 보관 (직접 찍은 것, AI 로 만든 그림).
 * 파일 종류는 올린 사람이 붙인 이름이 아니라 파일 앞부분(매직 바이트)으로 판단하고, 저장 이름은 새로 만든다.
 * 화면에서는 "media:{저장 이름}" 으로 가리킨다.
 */
@Component
public class MediaStore {

    public record Saved(String ref, String kind, String original) {}

    private static final Map<String, String> TYPES = Map.of(
            "jpg", "image/jpeg", "png", "image/png", "webp", "image/webp",
            "mp4", "video/mp4", "mov", "video/quicktime", "webm", "video/webm");
    private static final String NAME = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png|webp|mp4|mov|webm)";
    private static final long MAX_IMAGE = 30L << 20;

    private final Path dir;

    public MediaStore(@Value("${mjos.media.dir:./data/media}") String dir) {
        this.dir = Path.of(dir).toAbsolutePath().normalize();
    }

    public Saved save(MultipartFile f) {
        if (f == null || f.isEmpty()) throw new BusinessException("빈 파일이에요");
        String ext;
        try (InputStream in = f.getInputStream()) {
            ext = sniff(in.readNBytes(16));
        } catch (IOException e) {
            throw new BusinessException("파일을 읽지 못했어요");
        }
        if (ext == null) throw new BusinessException("사진(JPG·PNG·WEBP)이나 영상(MP4·MOV·WEBM)만 올릴 수 있어요. 아이폰 HEIC 사진은 '호환성 우선'으로 바꿔 주세요");
        if (TYPES.get(ext).startsWith("image/") && f.getSize() > MAX_IMAGE) throw new BusinessException("사진은 30MB까지예요");
        String name = UUID.randomUUID() + "." + ext;
        try {
            Files.createDirectories(dir);
            try (InputStream in = f.getInputStream()) {
                Files.copy(in, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("미디어 저장 실패", e);
        }
        String orig = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
        return new Saved("media:" + name, TYPES.get(ext).startsWith("video/") ? "video" : "image", orig.length() > 100 ? orig.substring(0, 100) : orig);
    }

    /** 저장 이름 → 파일 (형식이 맞지 않거나 없으면 빈 값) */
    public Optional<FileSystemResource> load(String name) {
        if (name == null || !name.matches(NAME)) return Optional.empty();
        Path p = dir.resolve(name);
        return Files.isRegularFile(p) ? Optional.of(new FileSystemResource(p)) : Optional.empty();
    }

    public static String contentType(String name) {
        return TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream");
    }

    /** 파일 앞 16바이트로 종류 판단 */
    static String sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8 && (b[2] & 0xff) == 0xFF) return "jpg";
        if (b.length >= 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        if (b.length >= 4 && (b[0] & 0xff) == 0x1A && (b[1] & 0xff) == 0x45 && (b[2] & 0xff) == 0xDF && (b[3] & 0xff) == 0xA3) return "webm";
        if (b.length >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            String brand = new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (brand.startsWith("qt")) return "mov";
            if (brand.startsWith("hei") || brand.startsWith("mif1") || brand.startsWith("avif")) return null;   // HEIC·AVIF 사진은 브라우저가 못 그림
            return "mp4";
        }
        return null;
    }
}
