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
        String key = System.getenv(config.getApiKeyEnv());
        if (key == null || key.trim().isEmpty()) throw new AiCallException("AI_CONFIG_ERROR", false, null);
        long start = System.nanoTime();
        // 每次调用禁用SDK自动重试，重试次数由持久化Worker控制。
        OpenAIClient client = null;
        try {
            client = OpenAIOkHttpClient.builder().apiKey(key).baseUrl(config.getEndpoint())
                    .timeout(Duration.ofSeconds(config.getTimeoutSeconds())).maxRetries(0).build();
            ChatCompletionCreateParams params = buildParams(config, system, user);
            log.info("AI_PROVIDER_CALL_START provider={} model={}", provider, config.getModel());
            try (HttpResponseFor<ChatCompletion> raw = client.chat().completions().withRawResponse().create(params)) {
                ChatCompletion completion = raw.parse();
                if (completion.choices().size() != 1) throw new AiCallException("INVALID_OUTPUT", true, null);
                ChatCompletion.Choice choice = completion.choices().get(0);
                String finish = choice.finishReason().asString();
                if ("content_filter".equals(finish) || choice.message().refusal().isPresent()) throw new AiCallException("CONTENT_REFUSED", false, null);
                Long input = completion.usage().map(u -> u.promptTokens()).orElse(null);
                Long output = completion.usage().map(u -> u.completionTokens()).orElse(null);
                BigDecimal cost = null;
                if (input != null && output != null && config.getInputPricePerMillion() != null && config.getOutputPricePerMillion() != null) {
                    cost = config.getInputPricePerMillion().multiply(BigDecimal.valueOf(input))
                            .add(config.getOutputPricePerMillion().multiply(BigDecimal.valueOf(output))).movePointLeft(6);
                }
                log.info("AI_PROVIDER_CALL_SUCCESS provider={} model={} latencyMs={}", provider,
                        config.getModel(), (System.nanoTime() - start) / 1000000);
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
        ChatCompletionCreateParams.Builder builder = ChatCompletionCreateParams.builder()
                .model(config.getModel()).addSystemMessage(system).addUserMessage(user);
        // 按官方主机精确识别，不改变其他OpenAI兼容服务的请求参数。
        if ("api.deepseek.com".equalsIgnoreCase(java.net.URI.create(config.getEndpoint()).getHost())) {
            builder.maxTokens(config.getMaxOutputTokens());
        } else {
            builder.maxCompletionTokens(config.getMaxOutputTokens());
        }
        return builder.build();
    }
}
