package com.mjos.printing;

import com.mjos.core.Notifier;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 웹앱이 쓰는 API: 화면에 필요한 값(계산된 단계·합계·스풀 수)이 JSON에 실리는지, 잘못된 요청은 안내 문구로 막히는지 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY,
        refresh = AutoConfigureEmbeddedDatabase.RefreshMode.AFTER_EACH_TEST_METHOD)
class PrintingApiTest {

    @Autowired MockMvc mvc;
    @MockitoBean Notifier notifier;

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    @Test
    void 키_없으면_차단() throws Exception {
        mvc.perform(get("/api/3d")).andExpect(status().isUnauthorized());
    }

    @Test
    void 등록_주문_화면데이터_홈() throws Exception {
        mvc.perform(k(post("/api/3d/catalog/filaments")).content("""
                {"material":"PLA","colorName":"갈색","hex":"#8a5a33","minSpools":2,"initialSpools":1,"initialOpenG":300}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(1));
        mvc.perform(k(post("/api/3d/catalog/products")).content("""
                {"name":"키링","price":9000,"gramsEst":9,"parts":{}}""")).andExpect(status().isOk());
        mvc.perform(k(post("/api/3d/orders")).content("""
                {"channel":"dm","customer":"@hana","items":[{"productId":1,"qty":2,"colors":[1]}]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("AWAITING_PAYMENT"))
                .andExpect(jsonPath("$.total").value(18000));

        mvc.perform(k(get("/api/3d"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.filaments[0].spools").value(1))
                .andExpect(jsonPath("$.filaments[0].openG").value(300))
                .andExpect(jsonPath("$.filaments[0].low").value(true))
                .andExpect(jsonPath("$.filaments[0].name").value("PLA 갈색"))
                .andExpect(jsonPath("$.orders[0].customer").value("@hana"))
                .andExpect(jsonPath("$.reasons.ORDER_CANCEL[0]").value("고객 변심"));

        mvc.perform(k(get("/api/home"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.tasks[0].urgency").value("RED"))   // 갈색 재고 부족
                .andExpect(jsonPath("$.tasks[?(@.title == '#1 @hana 입금 확인')].actions[0].kind").value("order.pay"));
    }

    @Test
    void 업무_규칙_위반은_400과_안내문구() throws Exception {
        mvc.perform(k(post("/api/3d/orders/99/cancel")).content("{\"reason\":\"아무 말\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("사유를 목록에서 골라주세요"));
        mvc.perform(k(post("/api/3d/stock/nope/1/in")).content("{\"unit\":\"ea\",\"qty\":1}"))
                .andExpect(status().isBadRequest());
    }
}
