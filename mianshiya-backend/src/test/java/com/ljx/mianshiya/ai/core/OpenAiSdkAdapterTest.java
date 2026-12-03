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

    @Test void multiMessagesPreserveRoleOrder() {
        AiConfig.Provider config = new AiConfig.Provider();
        config.setEndpoint("https://api.openai.com/v1"); config.setModel("test"); config.setMaxOutputTokens(100);
        ChatCompletionCreateParams params = OpenAiSdkAdapter.buildParams(config, java.util.Arrays.asList(
                AiMessage.system("规则"), AiMessage.user("开始"), AiMessage.assistant("第一问"), AiMessage.user("回答")));
        assertEquals(4, params.messages().size());
        assertTrue(params.messages().get(0).isSystem());
        assertTrue(params.messages().get(1).isUser());
        assertTrue(params.messages().get(2).isAssistant());
        assertTrue(params.messages().get(3).isUser());
        assertThrows(AiCallException.class, () -> OpenAiSdkAdapter.buildParams(config,
                java.util.Collections.singletonList(new AiMessage("tool", "不允许角色"))));
    }

    private ChatCompletionCreateParams params(String endpoint) {
        AiConfig.Provider config = new AiConfig.Provider();
        config.setEndpoint(endpoint);
        config.setModel("deepseek-flash");
        config.setMaxOutputTokens(3000);
        return OpenAiSdkAdapter.buildParams(config, "system", "user");
    }
}
