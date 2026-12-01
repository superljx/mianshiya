package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;

public interface AiProviderAdapter {
    AiResult generate(String provider, AiConfig.Provider config, String system, String user);
}
