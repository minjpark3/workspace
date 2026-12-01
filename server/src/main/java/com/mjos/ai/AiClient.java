package com.mjos.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolUnion;
import com.mjos.config.MjosProperties;
import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Claude 호출 단일 창구. 월 예산 상한(Hard Cap)을 넘으면 호출 자체를 막고, 모든 호출의 토큰·비용을 ai_usage에 남긴다.
 */
@Component
public class AiClient {

    private final MjosProperties.Ai cfg;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private volatile AnthropicClient client;

    public AiClient(MjosProperties props, JdbcClient jdbc, AuditLog audit) {
        this.cfg = props.ai();
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public boolean enabled() {
        return cfg != null && cfg.enabled();
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) client = AnthropicOkHttpClient.builder().apiKey(cfg.apiKey()).build();
            }
        }
        return client;
    }

    public BigDecimal spentThisMonthUsd() {
        return jdbc.sql("select coalesce(sum(cost_usd),0) from ai_usage where created_at >= date_trunc('month', now())")
                .query(BigDecimal.class).single();
    }

    public String complete(String purpose, String system, String user, long maxTokens) {
        Message res = send(purpose, MessageCreateParams.builder()
                .model(cfg.model())
                .maxTokens(maxTokens)
                .system(system)
                .addUserMessage(user));
        return text(res);
    }

    /** 도구 정의와 함께 한 번 호출. 도구는 '제안'일 뿐 여기서 실행하지 않는다 (호출자가 사용자 확인 후 실행). */
    public Message withTools(String purpose, String system, String user, List<Tool> tools, long maxTokens) {
        var b = MessageCreateParams.builder()
                .model(cfg.model())
                .maxTokens(maxTokens)
                .system(system)
                .addUserMessage(user);
        for (Tool t : tools) b.addTool(ToolUnion.ofTool(t));
        return send(purpose, b);
    }

    private Message send(String purpose, MessageCreateParams.Builder builder) {
        if (!enabled()) throw new BusinessException("AI가 설정되지 않았습니다 (.env 의 ANTHROPIC_API_KEY)");
        BigDecimal spent = spentThisMonthUsd();
        if (spent.doubleValue() >= cfg.monthlyBudgetUsd()) {
            throw new BusinessException("이번 달 AI 예산 상한($" + cfg.monthlyBudgetUsd() + ")에 도달해 호출을 막았습니다. 사용액 $" + spent);
        }
        MessageCreateParams params = builder
                // 안전 분류기가 거절하면 서버가 다른 모델로 자동 재시도
                .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                .build();
        Message res = client().messages().create(params);
        record(purpose, res);
        String stop = res.stopReason().map(Object::toString).orElse("");
        if (stop.toLowerCase().contains("refusal")) {
            throw new BusinessException("AI가 이 요청을 거절했습니다. 표현을 바꿔 다시 시도해 주세요.");
        }
        return res;
    }

    public static String text(Message res) {
        return res.content().stream()
                .flatMap(b -> b.text().stream())
                .map(t -> t.text())
                .collect(Collectors.joining("\n")).trim();
    }

    private void record(String purpose, Message res) {
        long in = res.usage().inputTokens();
        long out = res.usage().outputTokens();
        BigDecimal cost = BigDecimal.valueOf(in * cfg.inputUsdPerMtok() / 1_000_000.0 + out * cfg.outputUsdPerMtok() / 1_000_000.0)
                .setScale(4, RoundingMode.HALF_UP);
        jdbc.sql("insert into ai_usage(purpose, model, input_tokens, output_tokens, cost_usd) values (?,?,?,?,?)")
                .params(purpose, cfg.model(), in, out, cost).update();
        BigDecimal spent = spentThisMonthUsd();
        if (spent.doubleValue() >= cfg.monthlyBudgetUsd() * 0.8) {
            audit.warn("ai", "AI 월 예산 80% 도달: $" + spent + " / $" + cfg.monthlyBudgetUsd());
        }
    }
}
