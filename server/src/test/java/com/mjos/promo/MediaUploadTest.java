package com.mjos.promo;

import com.jayway.jsonpath.JsonPath;
import com.mjos.core.Notifier;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 직접 찍은 사진·영상·AI 그림 올리기: 종류는 파일 내용으로 판단, 저장 이름은 새로, 엉뚱한 이름으로는 못 읽음 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class MediaUploadTest {

    @TempDir static Path dir;

    @DynamicPropertySource
    static void media(DynamicPropertyRegistry r) {
        r.add("mjos.media.dir", () -> dir.toString());
    }

    @Autowired MockMvc mvc;
    @MockitoBean Notifier notifier;

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1};
    static final byte[] MP4 = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0};
    static final byte[] HEIC = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c', 0, 0, 0, 0};

    @Test
    void 사진_영상_올리고_다시_읽기() throws Exception {
        String res = mvc.perform(multipart("/api/promo/media").file(new MockMultipartFile("files", "a.png", "image/png", JPEG))
                        .file(new MockMultipartFile("files", "clip.MOV", "video/quicktime", MP4)).header("X-API-Key", "test-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].kind").value("image")).andExpect(jsonPath("$[1].kind").value("video"))
                .andReturn().getResponse().getContentAsString();
        String ref = JsonPath.read(res, "$[0].ref");
        assertThat(ref).matches("media:[0-9a-f-]{36}\\.jpg");   // 붙인 이름(.png)이 아니라 내용(JPEG)으로
        mvc.perform(get("/api/promo/media/" + ref.substring(6)).header("X-API-Key", "test-key"))
                .andExpect(status().isOk()).andExpect(content().contentType("image/jpeg")).andExpect(content().bytes(JPEG));
        String vid = JsonPath.read(res, "$[1].ref");
        assertThat(vid).endsWith(".mp4");
    }

    @Test
    void 막는_것() throws Exception {
        mvc.perform(multipart("/api/promo/media").file(new MockMultipartFile("files", "x.jpg", "image/jpeg", "<script>".getBytes()))
                .header("X-API-Key", "test-key")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/promo/media").file(new MockMultipartFile("files", "IMG.HEIC", "image/heic", HEIC))
                .header("X-API-Key", "test-key")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("HEIC")));
        mvc.perform(get("/api/promo/media/..%2F..%2Fetc%2Fpasswd").header("X-API-Key", "test-key")).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/promo/media/not-a-uuid.jpg").header("X-API-Key", "test-key")).andExpect(status().isNotFound());
    }
}
