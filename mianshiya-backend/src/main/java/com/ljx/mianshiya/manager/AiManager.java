package com.ljx.mianshiya.manager;

import com.ljx.mianshiya.ai.core.*;
import com.ljx.mianshiya.config.AiConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import javax.annotation.PostConstruct;
import java.net.URI;

@Slf4j
@Component
public class AiManager {
    private final AiConfig config;
    private final AiProviderAdapter adapter;
    private final ProviderLimiter limiter;
    private boolean valid;

    public AiManager(AiConfig config, AiProviderAdapter adapter, ProviderLimiter limiter) {
        this.config = config; this.adapter = adapter; this.limiter = limiter;
    }

    @PostConstruct
    public void validateConfiguration() {
        valid = false;
        if (!config.isEnabled()) return;
        try {
            validateProvider(config.getPrimaryProvider());
            if (config.isFallbackEnabled()) validateProvider(config.getFallbackProvider());
            valid = true;
        } catch (RuntimeException e) {
            log.error("AI配置无效，AI调用已禁用，已有业务不受影响");
        }
    }

    private void validateProvider(String id) {
        AiConfig.Provider p = config.getProviders().get(id);
        if (p == null || p.getEndpoint() == null || !p.getAllowedEndpoints().contains(p.getEndpoint())
                || p.getModel() == null || p.getModel().trim().isEmpty() || p.getApiKeyEnv() == null
                || !p.getApiKeyEnv().matches("[A-Za-z_][A-Za-z0-9_]*")
                || System.getenv(p.getApiKeyEnv()) == null || p.getTimeoutSeconds() <= 0
                || p.getMaxInputTokens() <= 0 || p.getMaxOutputTokens() <= 0 || p.getConcurrency() <= 0
                || p.getRpm() <= 0 || p.getTpm() <= 0 || p.getInputPricePerMillion() == null
                || p.getOutputPricePerMillion() == null || p.getInputPricePerMillion().signum() < 0
                || p.getOutputPricePerMillion().signum() < 0) throw new IllegalArgumentException();
        URI uri = URI.create(p.getEndpoint());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) throw new IllegalArgumentException();
    }

    public boolean isAvailable() { return config.isEnabled() && valid; }

    public AiResult generate(String scene, String systemPrompt, String userPrompt) {
        if (!config.isEnabled()) throw new AiCallException("AI_DISABLED", false, null);
        if (!valid) throw new AiCallException("AI_CONFIG_ERROR", false, null);
        try { return call(scene, config.getPrimaryProvider(), systemPrompt, userPrompt); }
        catch (AiCallException e) {
            // 不因内容拒绝、格式问题、鉴权、429或不确定网络超时切换模型重复计费。
            if (!config.isFallbackEnabled() || !"PROVIDER_UNAVAILABLE".equals(e.getCode())
                    || config.getPrimaryProvider().equals(config.getFallbackProvider())) throw e;
            return call(scene, config.getFallbackProvider(), systemPrompt, userPrompt);
        }
    }

    private AiResult call(String scene, String provider, String system, String user) {
        AiConfig.Provider p = config.getProviders().get(provider);
        if (system == null || user == null) throw new AiCallException("INVALID_INPUT", false, null);
        // UTF-8字节数是偏保守的输入token上界，不冒充模型精确tokenizer。
        long upperBound = (long) system.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + user.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (upperBound > p.getMaxInputTokens()) throw new AiCallException("INPUT_TOO_LONG", false, null);
        long total = upperBound + 1024L + p.getMaxOutputTokens();
        if (total > Integer.MAX_VALUE) throw new AiCallException("INPUT_TOO_LONG", false, null);
        limiter.acquire(provider, p, (int) total);
        long start = System.nanoTime();
        AiCallObserver observer = AiCallObserver.current();
        AiResult result = null;
        AiCallException failure = null;
        boolean started = false;
        try {
            if (observer == null) throw new AiCallException("AI_AUDIT_REQUIRED", false, null);
            try { observer.before(provider, p.getModel(), worstCaseCost(provider)); }
            catch (AiCallException e) {
                if ("PROVIDER_UNAVAILABLE".equals(e.getCode())) throw new AiCallException("AI_PRECALL_GUARD_FAILED", false, null);
                throw e;
            } catch (RuntimeException e) { throw new AiCallException("AI_PRECALL_GUARD_FAILED", false, null); }
            started = true;
            result = adapter.generate(provider, p, system, user);
            if (!"stop".equals(result.getFinishReason())) {
                throw new AiCallException("content_filter".equals(result.getFinishReason()) ? "CONTENT_REFUSED" : "OUTPUT_TRUNCATED", !"content_filter".equals(result.getFinishReason()), null);
            }
            log.info("AI调用完成 provider={} latencyMs={} inputTokens={} outputTokens={}", provider, result.getLatencyMs(), result.getInputTokens(), result.getOutputTokens());
            return result;
        } catch (AiCallException e) {
            failure = e;
            log.warn("AI调用失败 provider={} code={} latencyMs={}", provider, e.getCode(), (System.nanoTime() - start) / 1000000);
            throw e;
        } catch (RuntimeException e) {
            failure = new AiCallException("AI_INTERNAL_ERROR", false, null);
            throw failure;
        } finally {
            try {
                if (started) try { observer.after(provider, result, failure); }
                catch (RuntimeException e) { throw new AiCallException("AI_AUDIT_FAILED", false, null); }
            } finally { limiter.release(provider); }
        }
    }

    public java.math.BigDecimal worstCaseCost(String provider) {
        AiConfig.Provider p = config.getProviders().get(provider);
        if (p == null || p.getInputPricePerMillion() == null || p.getOutputPricePerMillion() == null) {
            throw new AiCallException("AI_PRICE_UNCONFIGURED", false, null);
        }
        // 为消息角色及协议token预留固定安全余量。
        return p.getInputPricePerMillion().multiply(java.math.BigDecimal.valueOf((long) p.getMaxInputTokens() + 1024))
                .add(p.getOutputPricePerMillion().multiply(java.math.BigDecimal.valueOf(p.getMaxOutputTokens()))).movePointLeft(6);
    }
}
