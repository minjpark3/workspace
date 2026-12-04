package com.mjos.interior;

import com.mjos.config.MjosProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 홈페이지가 꺼져 있거나 설정이 없을 때: 예외 대신 "연결 안 됨" 안내 */
class SiteDownTest {

    private SiteClient client(String url, String key) {
        return new SiteClient(new MjosProperties("Asia/Seoul", null, null, new MjosProperties.Site(url, key), null));
    }

    @Test
    void 설정_없음() {
        SiteClient c = client("", "");
        assertThat(c.configured()).isFalse();
        assertThatThrownBy(c::quotes).isInstanceOf(SiteClient.SiteDown.class).hasMessageContaining("SITE_URL");
    }

    @Test
    void 꺼진_홈페이지() {
        SiteClient c = client("http://127.0.0.1:1", "k");
        assertThatThrownBy(c::quotes).isInstanceOf(SiteClient.SiteDown.class).hasMessageContaining("연결하지 못했어요");
    }
}
