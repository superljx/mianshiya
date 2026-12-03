package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.http.HttpResponseFor;
import com.openai.errors.OpenAIServiceException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIException;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

@lombok.extern.slf4j.Slf4j
@Component
public class OpenAiSdkAdapter implements AiProviderAdapter {
    @Override
    public AiResult generate(String provider, AiConfig.Provider config, String system, String user) {
        return generateMessages(provider, config, java.util.Arrays.asList(AiMessage.system(system), AiMessage.user(user)));
    }

    @Override
    public AiResult generateMessages(String provider, AiConfig.Provider config, List<AiMessage> messages) {
        String key = System.getenv(config.getApiKeyEnv());
        if (key == null || key.trim().isEmpty()) throw new AiCallException("AI_CONFIG_ERROR", false, null);
        long start = System.nanoTime();
        // 每次调用禁用SDK自动重试，重试次数由持久化Worker控制。
        OpenAIClient client = null;
        try {
            client = OpenAIOkHttpClient.builder().apiKey(key).baseUrl(config.getEndpoint())
                    .timeout(Duration.ofSeconds(config.getTimeoutSeconds())).maxRetries(0).build();
            ChatCompletionCreateParams params = buildParams(config, messages);
            log.info("AI_PROVIDER_CALL_START provider={} model={}", provider, config.getModel());
            try (HttpResponseFor<ChatCompletion> raw = client.chat().completions().withRawResponse().create(params)) {
                ChatCompletion completion = raw.parse();
                if (completion.choices().size() != 1) throw new AiCallException("INVALID_OUTPUT", true, null);
                ChatCompletion.Choice choice = completion.choices().get(0);
                String finish = choice.finishReason().asString();
                // 保留拒绝响应的usage交给Manager判定，确保已消耗token仍能后结算。
                if (choice.message().refusal().isPresent()) finish = "content_filter";
                Long input = completion.usage().map(u -> u.promptTokens()).orElse(null);
                Long output = completion.usage().map(u -> u.completionTokens()).orElse(null);
                BigDecimal cost = null;
                if (input != null && output != null && config.getInputPricePerMillion() != null && config.getOutputPricePerMillion() != null) {
                    cost = config.getInputPricePerMillion().multiply(BigDecimal.valueOf(input))
                            .add(config.getOutputPricePerMillion().multiply(BigDecimal.valueOf(output))).movePointLeft(6);
                }
                String safeFinish = finish != null && finish.matches("[A-Za-z_]{1,40}") ? finish : "unknown";
                // 请求返回不等于完整业务结果；只记录元数据，不输出候选人回答或报告正文。
                log.info("AI_PROVIDER_CALL_SUCCESS provider={} model={} latencyMs={} finishReason={} inputTokens={} outputTokens={} maxOutputTokens={}", provider,
                        config.getModel(), (System.nanoTime() - start) / 1000000, safeFinish, input, output, config.getMaxOutputTokens());
                return new AiResult(choice.message().content().orElse(""), finish, input, output, provider,
                        completion.model(), raw.requestId().orElse(null), (System.nanoTime() - start) / 1000000, cost);
            }
        } catch (OpenAIServiceException e) {
            int status = e.statusCode();
            log.warn("AI_PROVIDER_CALL_FAILED provider={} status={}", provider, status);
            Integer retryAfter = null;
            List<String> values = e.headers().values("retry-after");
            if (!values.isEmpty()) try { retryAfter = Math.max(1, Integer.parseInt(values.get(0))); } catch (NumberFormatException ignored) { }
            String code = status == 429 ? "RATE_LIMITED" : status == 401 || status == 403 ? "AI_AUTH_ERROR" : status >= 500 ? "PROVIDER_UNAVAILABLE" : "AI_REQUEST_REJECTED";
            throw new AiCallException(code, status == 429 || status == 408 || status >= 500, retryAfter);
        } catch (OpenAIIoException e) {
            log.warn("AI_PROVIDER_CALL_FAILED provider={} code=AI_NETWORK_ERROR", provider);
            throw new AiCallException("AI_NETWORK_ERROR", true, null);
        } catch (OpenAIException e) {
            throw new AiCallException("AI_INVALID_RESPONSE", false, null);
        } finally { if (client != null) client.close(); }
    }

    static ChatCompletionCreateParams buildParams(AiConfig.Provider config, String system, String user) {
        return buildParams(config, java.util.Arrays.asList(AiMessage.system(system), AiMessage.user(user)));
    }

    static ChatCompletionCreateParams buildParams(AiConfig.Provider config, List<AiMessage> messages) {
        ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder().model(config.getModel());
        for (AiMessage message : messages) {
            switch (message.getRole()) {
                case "system": builder.addSystemMessage(message.getContent()); break;
                case "user": builder.addUserMessage(message.getContent()); break;
                case "assistant": builder.addAssistantMessage(message.getContent()); break;
                default: throw new AiCallException("INVALID_INPUT", false, null);
            }
        }
        // 按官方主机精确识别，不改变其他OpenAI兼容服务的请求参数。
        if ("api.deepseek.com".equalsIgnoreCase(java.net.URI.create(config.getEndpoint()).getHost())) {
            builder.maxTokens(config.getMaxOutputTokens());
        } else {
            builder.maxCompletionTokens(config.getMaxOutputTokens());
        }
        return builder.build();
    }
}
