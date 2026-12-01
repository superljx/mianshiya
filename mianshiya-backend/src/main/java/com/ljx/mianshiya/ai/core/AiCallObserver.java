package com.ljx.mianshiya.ai.core;

import java.math.BigDecimal;

/** Worker用同步作用域逐次审计SDK调用，包含主备两次尝试。 */
public interface AiCallObserver {
    void before(String provider, String model, BigDecimal worstCost);
    void after(String provider, AiResult result, AiCallException error);

    static Scope bind(AiCallObserver observer) {
        AiCallObserver previous = Context.CURRENT.get();
        Context.CURRENT.set(observer);
        return () -> {
            if (previous == null) Context.CURRENT.remove();
            else Context.CURRENT.set(previous);
        };
    }

    static AiCallObserver current() { return Context.CURRENT.get(); }

    interface Scope extends AutoCloseable { @Override void close(); }

    final class Context {
        private Context() { }
        private static final ThreadLocal<AiCallObserver> CURRENT = new ThreadLocal<>();
    }
}
