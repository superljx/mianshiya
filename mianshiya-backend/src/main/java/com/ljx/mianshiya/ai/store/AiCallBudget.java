package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.ai.core.AiCallException;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;

/** 每次外部调用前保守扣额，未知费用不退还；Redis异常时禁止调用。 */
@Service
public class AiCallBudget {
    private final StringRedisTemplate redis;
    private final Environment env;
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>(
            "for i=1,3 do if tonumber(redis.call('GET',KEYS[i]) or '0')+tonumber(ARGV[1])>tonumber(ARGV[i+1]) then return 0 end end " +
            "for i=1,3 do redis.call('INCRBY',KEYS[i],ARGV[1]); if i<3 then redis.call('EXPIRE',KEYS[i],ARGV[5]); end; end return 1", Long.class);
    public AiCallBudget(StringRedisTemplate redis, Environment env) { this.redis = redis; this.env = env; }
    public void reserve(Map<String, Object> task) { reserve(task, BigDecimal.ZERO); }
    public void reserve(Map<String, Object> task, BigDecimal worstCost) {
        try {
            if (worstCost == null || worstCost.signum() < 0 || worstCost.compareTo(env.getProperty("ai.reservation-per-item", BigDecimal.class, BigDecimal.ONE)) > 0) throw new AiCallException("RESERVATION_TOO_SMALL", false, null);
            long unit = units(env.getProperty("ai.reservation-per-item", BigDecimal.class, BigDecimal.ONE));
            long daily = units(env.getProperty("ai.daily-budget", BigDecimal.class, new BigDecimal("10")));
            long admin = units(env.getProperty("ai.admin-daily-budget", BigDecimal.class, new BigDecimal("50")));
            long taskLimit = units(new BigDecimal(task.get("reservedCost").toString()));
            String date = LocalDate.now().toString();
            Long ok = redis.execute(RESERVE, Arrays.asList("ai:budget:global:" + date,
                    "ai:budget:admin:" + task.get("adminId") + ":" + date,
                    "ai:budget:task:" + task.get("id")), String.valueOf(unit), String.valueOf(daily),
                    String.valueOf(admin), String.valueOf(taskLimit), "172800");
            if (!Long.valueOf(1).equals(ok)) throw new AiCallException("BUDGET_EXHAUSTED", false, null);
        } catch (AiCallException e) { throw e; }
        catch (RuntimeException e) { throw new AiCallException("BUDGET_UNAVAILABLE", true, null); }
    }
    private long units(BigDecimal value) {
        if (value.signum() <= 0) throw new AiCallException("BUDGET_CONFIG_ERROR", false, null);
        return value.movePointRight(6).setScale(0, java.math.RoundingMode.CEILING).longValueExact();
    }
}
