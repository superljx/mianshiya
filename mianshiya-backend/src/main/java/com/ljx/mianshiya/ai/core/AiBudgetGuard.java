package com.ljx.mianshiya.ai.core;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;

/** @deprecated 仅保留早期原子脚本测试，不注册Bean；实际调用统一使用store.AiCallBudget。 */
@Deprecated
public class AiBudgetGuard {
    private final StringRedisTemplate redis;
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>(
            "local old=tonumber(redis.call('get',KEYS[1]) or '0'); local amount=tonumber(ARGV[1]); " +
            "if old+amount>tonumber(ARGV[2]) then return 0 end; redis.call('incrby',KEYS[1],ARGV[1]); " +
            "if redis.call('ttl',KEYS[1])<0 then redis.call('expire',KEYS[1],ARGV[3]) end; return 1", Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "local old=tonumber(redis.call('get',KEYS[1]) or '0'); local amount=tonumber(ARGV[1]); " +
            "if old<amount then return 0 end; redis.call('decrby',KEYS[1],ARGV[1]); return 1", Long.class);

    public AiBudgetGuard(StringRedisTemplate redis) { this.redis = redis; }

    public void reserve(String key, BigDecimal amount, BigDecimal limit, long ttlSeconds) {
        if (ttlSeconds <= 0 || limit == null || limit.signum() < 0) throw new IllegalArgumentException("无效预算参数");
        long micros = micros(amount);
        try {
            Long result = redis.execute(RESERVE, Collections.singletonList("ai:budget:" + key), String.valueOf(micros), String.valueOf(micros(limit)), String.valueOf(ttlSeconds));
            if (!Long.valueOf(1).equals(result)) throw new AiCallException("BUDGET_EXCEEDED", false, null);
        } catch (AiCallException e) { throw e; }
        catch (RuntimeException e) { throw new AiCallException("BUDGET_UNAVAILABLE", true, 60); }
    }

    /** 仅对确定未计费的调用释放；超时等不确定调用保留预留供对账。 */
    public void release(String key, BigDecimal amount) {
        long value = micros(amount);
        try {
            Long result = redis.execute(RELEASE, Collections.singletonList("ai:budget:" + key), String.valueOf(value));
            if (!Long.valueOf(1).equals(result)) throw new AiCallException("BUDGET_RELEASE_CONFLICT", false, null);
        } catch (AiCallException e) { throw e; }
        catch (RuntimeException e) { throw new AiCallException("BUDGET_UNAVAILABLE", true, 60); }
    }

    private static long micros(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) throw new IllegalArgumentException("预算不得为负数");
        long value = amount.movePointRight(6).setScale(0, RoundingMode.CEILING).longValueExact();
        if (value > 9000000000000000L) throw new IllegalArgumentException("预算超出精度范围");
        return value;
    }
}
