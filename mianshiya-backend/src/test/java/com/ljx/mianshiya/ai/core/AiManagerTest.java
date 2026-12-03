package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;
import com.ljx.mianshiya.manager.AiManager;
import org.junit.jupiter.api.Test;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiManagerTest {
    private AiCallObserver.Scope scope;

    @org.junit.jupiter.api.BeforeEach void bindAudit() {
        scope = AiCallObserver.bind(new AiCallObserver() {
            public void before(String provider, String model, java.math.BigDecimal worstCost) { }
            public void after(String provider, AiResult result, AiCallException error) { }
        });
    }

    @org.junit.jupiter.api.AfterEach void clearAudit() { scope.close(); }

    @Test void disabledDoesNotCallSdk() {
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(new AiConfig(), sdk, new ProviderLimiter());
        assertEquals("AI_DISABLED", assertThrows(AiCallException.class, () -> manager.generate("QUESTION", "s", "u")).getCode());
        verifyNoInteractions(sdk);
    }

    @Test void fallbackOnlyForUnavailableNotRefusalOrUncertainNetwork() {
        AiConfig config = configuration();
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(config, sdk, new ProviderLimiter());
        manager.validateConfiguration();
        when(sdk.generate(eq("primary"), any(), anyString(), anyString())).thenThrow(new AiCallException("PROVIDER_UNAVAILABLE", true, null));
        when(sdk.generate(eq("backup"), any(), anyString(), anyString())).thenReturn(success());
        assertEquals("正文", manager.generate("QUESTION", "s", "u").getText());
        verify(sdk, times(1)).generate(eq("primary"), any(), anyString(), anyString());
        verify(sdk, times(1)).generate(eq("backup"), any(), anyString(), anyString());
        for (String code : new String[]{"CONTENT_REFUSED", "AI_NETWORK_ERROR", "AI_AUTH_ERROR", "RATE_LIMITED"}) {
            reset(sdk);
            when(sdk.generate(eq("primary"), any(), anyString(), anyString())).thenThrow(new AiCallException(code, false, null));
            assertEquals(code, assertThrows(AiCallException.class, () -> manager.generate("QUESTION", "s", "u")).getCode());
            verify(sdk, never()).generate(eq("backup"), any(), anyString(), anyString());
        }
    }

    @Test void auditsEachFallbackAndRejectsMissingAuditScope() {
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(configuration(), sdk, new ProviderLimiter());
        manager.validateConfiguration();
        when(sdk.generate(eq("primary"), any(), anyString(), anyString())).thenThrow(new AiCallException("PROVIDER_UNAVAILABLE", true, null));
        when(sdk.generate(eq("backup"), any(), anyString(), anyString())).thenReturn(success());
        AiCallObserver audit = mock(AiCallObserver.class);
        try (AiCallObserver.Scope ignored = AiCallObserver.bind(audit)) {
            manager.generate("QUESTION", "s", "u");
        }
        verify(audit).before(eq("primary"), eq("mock-model"), any());
        verify(audit).before(eq("backup"), eq("mock-model"), any());
        verify(audit).after(eq("primary"), isNull(), any(AiCallException.class));
        verify(audit).after(eq("backup"), any(AiResult.class), isNull());
        try (AiCallObserver.Scope ignored = AiCallObserver.bind(null)) {
            assertEquals("AI_AUDIT_REQUIRED", assertThrows(AiCallException.class, () -> manager.generate("QUESTION", "s", "u")).getCode());
        }
    }

    @Test void rejectsTruncatedResultAndUnknownUsageStaysNull() {
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(configuration(), sdk, new ProviderLimiter());
        manager.validateConfiguration();
        AiResult result = success();
        when(sdk.generate(anyString(), any(), anyString(), anyString())).thenReturn(result);
        assertNull(manager.generate("ANSWER", "s", "u").getInputTokens());
        result.setFinishReason("length");
        assertEquals("OUTPUT_TRUNCATED", assertThrows(AiCallException.class, () -> manager.generate("ANSWER", "s", "u")).getCode());
    }

    @Test void reportTruncationIsAuditedWithoutFallbackOrAutomaticRetry() {
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(configuration(), sdk, new ProviderLimiter());
        manager.validateConfiguration();
        AiResult truncated = new AiResult("{", "length", 100L, 3000L, "primary", "mock-model", null, 1, null);
        when(sdk.generateMessages(eq("primary"), any(), anyList())).thenReturn(truncated);
        AiCallObserver audit = mock(AiCallObserver.class);
        try (AiCallObserver.Scope ignored = AiCallObserver.bind(audit)) {
            assertEquals("OUTPUT_TRUNCATED", assertThrows(AiCallException.class, () -> manager.generateMessages(
                    "INTERVIEW_REPORT", Collections.singletonList(AiMessage.user("冻结回答")))).getCode());
        }
        verify(sdk, times(1)).generateMessages(eq("primary"), any(), anyList());
        verify(sdk, never()).generateMessages(eq("backup"), any(), anyList());
        verify(audit).after(eq("primary"), same(truncated), argThat(e -> "OUTPUT_TRUNCATED".equals(e.getCode())));
    }

    @Test void unknownFinishReasonsAreNotMisreportedAsTruncation() {
        AiProviderAdapter sdk = mock(AiProviderAdapter.class);
        AiManager manager = new AiManager(configuration(), sdk, new ProviderLimiter());
        manager.validateConfiguration();
        for (String finish : new String[]{"tool_calls", "function_call", null, "unexpected\nvalue"}) {
            AiResult result = success();
            result.setFinishReason(finish);
            when(sdk.generate(anyString(), any(), anyString(), anyString())).thenReturn(result);
            assertEquals("UNEXPECTED_FINISH_REASON", assertThrows(AiCallException.class,
                    () -> manager.generate("ANSWER", "s", "u")).getCode());
        }
    }

    @Test void providerConcurrencyIsReleasedAndRateLimitsAreEnforced() {
        AiConfig.Provider p = new AiConfig.Provider();
        p.setConcurrency(1); p.setRpm(2);
        ProviderLimiter limiter = new ProviderLimiter();
        limiter.acquire("p", p, 10);
        assertThrows(AiCallException.class, () -> limiter.acquire("p", p, 10));
        limiter.release("p");
        limiter.acquire("p", p, 10);
        limiter.release("p");
        assertThrows(AiCallException.class, () -> limiter.acquire("p", p, 10));
    }

    private static AiResult success() { return new AiResult("正文", "stop", null, null, "backup", "model", null, 1, null); }

    private static AiConfig configuration() {
        AiConfig config = new AiConfig();
        config.setEnabled(true); config.setPrimaryProvider("primary"); config.setFallbackEnabled(true); config.setFallbackProvider("backup");
        AiConfig.Provider p = new AiConfig.Provider();
        p.setEndpoint("https://example.com/v1"); p.setAllowedEndpoints(Collections.singleton(p.getEndpoint()));
        // 仅验证环境变量存在，Mock适配器不会发送网络请求或使用该值。
        p.setApiKeyEnv(System.getenv("PATH") != null ? "PATH" : "Path"); p.setModel("mock-model");
        p.setInputPricePerMillion(java.math.BigDecimal.ONE); p.setOutputPricePerMillion(java.math.BigDecimal.ONE);
        config.getProviders().put("primary", p); config.getProviders().put("backup", p);
        return config;
    }
}
