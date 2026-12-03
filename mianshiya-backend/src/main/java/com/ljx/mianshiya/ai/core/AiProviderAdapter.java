package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;

public interface AiProviderAdapter {
    AiResult generate(String provider, AiConfig.Provider config, String system, String user);
    default AiResult generateMessages(String provider, AiConfig.Provider config, java.util.List<AiMessage> messages) {
        throw new AiCallException("MULTI_MESSAGE_UNSUPPORTED", false, null);
    }
}
