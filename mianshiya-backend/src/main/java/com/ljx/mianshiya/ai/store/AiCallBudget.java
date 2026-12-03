package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.ai.core.AiCallException;
import com.ljx.mianshiya.ai.core.AiResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 临时用户积分账本：调用前检查，按实际usage后扣；管理员不访问Redis。 */
@Service
public class AiCallBudget {
    private static final Logger log = LoggerFactory.getLogger(AiCallBudget.class);
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;
    private final StringRedisTemplate redis;
    private final Environment env;
    private final JdbcTemplate jdbc;
    private static final DefaultRedisScript<Long> SETTLE = new DefaultRedisScript<>(
            "if redis.call('GET',KEYS[2]) then return 0 end " +
            "local raw=redis.call('GET',KEYS[1]); if not raw or not string.match(raw,'^%-?%d+$') then return -1 end " +
            "local balance=tonumber(raw); local cost=tonumber(ARGV[1]); " +
            "if not balance or math.abs(balance)>9007199254740991 or balance~=math.floor(balance) then return -1 end " +
            "if not cost or cost<0 or cost>9007199254740991 or cost~=math.floor(cost) then return -1 end " +
            "if balance < -9007199254740991+cost then return -2 end " +
            "redis.call('DECRBY',KEYS[1],ARGV[1]); redis.call('SET',KEYS[2],'1'); return 1", Long.class);

    public AiCallBudget(StringRedisTemplate redis, Environment env, JdbcTemplate jdbc) {
        this.redis = redis; this.env = env; this.jdbc = jdbc;
    }

    public void reserve(Map<String, Object> task) { reserve(task, BigDecimal.ZERO); }
    public void reserve(Map<String, Object> task, BigDecimal worstCost) {
        check(Long.parseLong(task.get("adminId").toString()));
    }

    public void check(long userId) {
        try {
            if (isAdmin(userId)) return;
            configuredPoints("ai.credits.points-per-token", 1, false);
            String key = balanceKey(userId);
            initialize(key);
            String raw = redis.opsForValue().get(key);
            long balance;
            try {
                balance = Long.parseLong(raw);
                if (balance < -MAX_SAFE_INTEGER || balance > MAX_SAFE_INTEGER || !Long.toString(balance).equals(raw)) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                throw new AiCallException("BUDGET_LEDGER_INVALID", false, null);
            }
            if (balance <= 0) throw new AiCallException("BUDGET_EXHAUSTED", false, null);
        } catch (AiCallException e) { throw e; }
        catch (RuntimeException e) { throw new AiCallException("BUDGET_UNAVAILABLE", true, null); }
    }

    public void settle(long userId, String callId, AiResult result) {
        try {
            if (isAdmin(userId)) return;
            if (result == null || result.getInputTokens() == null || result.getOutputTokens() == null) {
                log.warn("AI_CREDITS_USAGE_MISSING userId={} callId={} provider={} model={} requestId={} inputTokens={} outputTokens={}",
                        userId, callId, result == null ? null : result.getProvider(), result == null ? null : result.getModel(),
                        result == null ? null : result.getRequestId(), result == null ? null : result.getInputTokens(),
                        result == null ? null : result.getOutputTokens());
                return;
            }
            if (callId == null || callId.trim().isEmpty()) throw new AiCallException("BUDGET_CALL_INVALID", false, null);
            long cost;
            try {
                if (result.getInputTokens() < 0 || result.getOutputTokens() < 0) throw new ArithmeticException();
                cost = Math.multiplyExact(Math.addExact(result.getInputTokens(), result.getOutputTokens()),
                        configuredPoints("ai.credits.points-per-token", 1, false));
                if (cost > MAX_SAFE_INTEGER) throw new ArithmeticException();
            } catch (ArithmeticException e) {
                throw new AiCallException("BUDGET_USAGE_INVALID", false, null);
            }
            String key = balanceKey(userId);
            initialize(key);
            Long status = redis.execute(SETTLE, Arrays.asList(key, "ai:credits:{" + userId + "}:call:" + callId), Long.toString(cost));
            if (Long.valueOf(-1).equals(status)) throw new AiCallException("BUDGET_LEDGER_INVALID", false, null);
            if (Long.valueOf(-2).equals(status)) throw new AiCallException("BUDGET_USAGE_INVALID", false, null);
            if (!Long.valueOf(0).equals(status) && !Long.valueOf(1).equals(status)) {
                throw new AiCallException("BUDGET_UNAVAILABLE", true, null);
            }
        } catch (AiCallException e) { throw e; }
        catch (RuntimeException e) { throw new AiCallException("BUDGET_UNAVAILABLE", true, null); }
    }

    private boolean isAdmin(long userId) {
        List<Map<String, Object>> users = jdbc.queryForList("SELECT userRole,isDelete FROM user WHERE id=?", userId);
        if (users.isEmpty()) throw new AiCallException("USER_NOT_FOUND", false, null);
        Map<String, Object> user = users.get(0);
        Object deleted = user.get("isDelete");
        if (!Boolean.FALSE.equals(deleted) && !"0".equals(String.valueOf(deleted))) {
            throw new AiCallException("USER_NOT_FOUND", false, null);
        }
        return "admin".equals(user.get("userRole"));
    }

    private String balanceKey(long userId) { return "ai:credits:{" + userId + "}:balance"; }

    private void initialize(String key) {
        redis.opsForValue().setIfAbsent(key, Long.toString(configuredPoints("ai.credits.initial-points", 10000, true)));
    }

    private long configuredPoints(String name, long defaultValue, boolean allowZero) {
        try {
            long value = Long.parseLong(env.getProperty(name, Long.toString(defaultValue)));
            if (value < (allowZero ? 0 : 1) || value > MAX_SAFE_INTEGER) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new AiCallException("BUDGET_CONFIG_ERROR", false, null);
        }
    }
}
