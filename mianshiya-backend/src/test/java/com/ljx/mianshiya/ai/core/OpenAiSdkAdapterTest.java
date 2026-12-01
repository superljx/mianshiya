package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 仅构造请求参数，不读取密钥、不发出网络请求。 */
class OpenAiSdkAdapterTest {
    @Test void deepSeekUsesDocumentedMaxTokens() {
        ChatCompletionCreateParams params = params("https://api.deepseek.com/v1");
        assertEquals(3000L, params.maxTokens().get().longValue());
        assertFalse(params.maxCompletionTokens().isPresent());
    }

    @Test void otherProvidersKeepExistingTokenParameter() {
        for (String endpoint : new String[]{"https://api.openai.com/v1", "https://api.deepseek.com.example.org/v1"}) {
            ChatCompletionCreateParams params = params(endpoint);
            assertEquals(3000L, params.maxCompletionTokens().get().longValue());
            assertFalse(params.maxTokens().isPresent());
        }
    }

    private ChatCompletionCreateParams params(String endpoint) {
        AiConfig.Provider config = new AiConfig.Provider();
        config.setEndpoint(endpoint);
        config.setModel("deepseek-flash");
        config.setMaxOutputTokens(3000);
        return OpenAiSdkAdapter.buildParams(config, "system", "user");
    }
}
