package com.ljx.mianshiya.ai.core;

import com.ljx.mianshiya.config.AiConfig;
import org.springframework.stereotype.Component;
import java.util.HashMap;
import java.util.Map;

/** 单进程保护；集群配额通过Redis预算与部署侧提供商配额共同控制。 */
@Component
public class ProviderLimiter {
    private final Map<String, Window> windows = new HashMap<>();

    public synchronized void acquire(String provider, AiConfig.Provider config, int tokens) {
        long minute = System.currentTimeMillis() / 60000;
        Window window = windows.computeIfAbsent(provider, k -> new Window());
        if (window.minute != minute) { window.minute = minute; window.requests = 0; window.tokens = 0; }
        if (window.active >= config.getConcurrency() || window.requests >= config.getRpm() || (long) window.tokens + tokens > config.getTpm()) {
            throw new AiCallException("RATE_LIMITED", true, 60);
        }
        window.active++; window.requests++; window.tokens += tokens;
    }

    public synchronized void release(String provider) {
        Window window = windows.get(provider);
        if (window != null && window.active > 0) window.active--;
    }

    private static class Window { long minute; int active; int requests; int tokens; }
}
