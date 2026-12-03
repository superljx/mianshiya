package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.ai.core.AiCallException;
import com.ljx.mianshiya.ai.core.AiResult;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiCallBudgetTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final MockEnvironment env = new MockEnvironment();

    private AiCallBudget budget(String role) {
        Map<String, Object> user = new HashMap<>();
        user.put("userRole", role); user.put("isDelete", 0);
        when(jdbc.queryForList("SELECT userRole,isDelete FROM user WHERE id=?", 2L)).thenReturn(Collections.singletonList(user));
        when(redis.opsForValue()).thenReturn(values);
        return new AiCallBudget(redis, env, jdbc);
    }

    @Test void adminBypassesUnavailableRedisAndInvalidCreditConfig() {
        AiCallBudget budget = budget("admin");
        env.withProperty("ai.credits.initial-points", "invalid").withProperty("ai.credits.points-per-token", "0");
        reset(redis);
        when(redis.opsForValue()).thenThrow(new IllegalStateException("不可用"));
        clearInvocations(redis);
        assertDoesNotThrow(() -> budget.check(2));
        assertDoesNotThrow(() -> budget.settle(2, "call-1", result(3L, 4L)));
        verifyNoInteractions(redis);
    }

    @Test void redisFailureDoesNotBypassUserBalance() {
        AiCallBudget budget = budget("user");
        when(redis.opsForValue()).thenThrow(new IllegalStateException("不可用"));
        AiCallException failure = assertThrows(AiCallException.class, () -> budget.check(2));
        assertEquals("BUDGET_UNAVAILABLE", failure.getCode());
        assertTrue(failure.isRetryable());
    }

    @Test void checkInitializesWithoutTtlAndDoesNotPrecharge() {
        AiCallBudget budget = budget("user");
        when(values.get("ai:credits:{2}:balance")).thenReturn("10000");
        budget.check(2);
        verify(values).setIfAbsent("ai:credits:{2}:balance", "10000");
        verify(values).get("ai:credits:{2}:balance");
        verifyNoMoreInteractions(values);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), any(Object[].class));
    }

    @Test void compatibilityReservationIgnoresOldMoneyLimits() {
        AiCallBudget budget = budget("user");
        when(values.get(anyString())).thenReturn("1");
        Map<String, Object> task = new HashMap<>(); task.put("adminId", 2L);
        assertDoesNotThrow(() -> budget.reserve(task, new BigDecimal("99999999")));
        verify(values).get("ai:credits:{2}:balance");
    }

    @Test void nonPositiveBalanceBlocksCalls() {
        AiCallBudget budget = budget("user");
        for (String balance : Arrays.asList("0", "-1", "-9007199254740991")) {
            when(values.get(anyString())).thenReturn(balance);
            AiCallException failure = assertThrows(AiCallException.class, () -> budget.check(2));
            assertEquals("BUDGET_EXHAUSTED", failure.getCode());
            assertFalse(failure.isRetryable());
        }
    }

    @Test void invalidLedgerBlocksCalls() {
        AiCallBudget budget = budget("user");
        for (String balance : Arrays.asList(null, "invalid", "1.5", "9007199254740992", "01")) {
            when(values.get(anyString())).thenReturn(balance);
            assertEquals("BUDGET_LEDGER_INVALID", assertThrows(AiCallException.class, () -> budget.check(2)).getCode());
        }
    }

    @Test void settlementUsesActualInputAndOutputTokensWithMultiplier() {
        AiCallBudget budget = budget("user");
        env.withProperty("ai.credits.points-per-token", "3");
        when(redis.execute(any(RedisScript.class), eq(Arrays.asList("ai:credits:{2}:balance", "ai:credits:{2}:call:call-1")), eq("21"))).thenReturn(1L);
        assertDoesNotThrow(() -> budget.settle(2, "call-1", result(3L, 4L)));
        verify(redis).execute(any(RedisScript.class), eq(Arrays.asList("ai:credits:{2}:balance", "ai:credits:{2}:call:call-1")), eq("21"));
        verify(values, never()).get(anyString());
    }

    @Test void settlementAllowsOverdraftAndAcceptsDuplicateNoop() {
        AiCallBudget budget = budget("user");
        when(values.get(anyString())).thenReturn("1");
        budget.check(2);
        when(redis.execute(any(RedisScript.class), anyList(), eq("7"))).thenReturn(1L, 0L);
        assertDoesNotThrow(() -> budget.settle(2, "call-1", result(3L, 4L)));
        assertDoesNotThrow(() -> budget.settle(2, "call-1", result(3L, 4L)));
        verify(values, times(1)).get(anyString());
    }

    @Test void missingUsageDoesNotInitializeOrCharge() {
        AiCallBudget budget = budget("user");
        clearInvocations(redis);
        budget.settle(2, "call-1", null);
        budget.settle(2, "call-2", result(null, 4L));
        budget.settle(2, "call-3", result(3L, null));
        verifyNoInteractions(redis, values);
    }

    @Test void missingAndDeletedUsersDoNotAccessRedis() {
        AiCallBudget budget = budget("user");
        clearInvocations(redis);
        when(jdbc.queryForList("SELECT userRole,isDelete FROM user WHERE id=?", 2L)).thenReturn(Collections.emptyList());
        assertEquals("USER_NOT_FOUND", assertThrows(AiCallException.class, () -> budget.check(2)).getCode());
        Map<String, Object> deleted = new HashMap<>(); deleted.put("userRole", "admin"); deleted.put("isDelete", 1);
        when(jdbc.queryForList("SELECT userRole,isDelete FROM user WHERE id=?", 2L)).thenReturn(Collections.singletonList(deleted));
        assertEquals("USER_NOT_FOUND", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1L, 1L))).getCode());
        verifyNoInteractions(redis, values);
    }

    @Test void booleanDeletionFlagFromJdbcIsSupported() {
        AiCallBudget budget = budget("admin");
        Map<String, Object> user = new HashMap<>(); user.put("userRole", "admin"); user.put("isDelete", false);
        when(jdbc.queryForList("SELECT userRole,isDelete FROM user WHERE id=?", 2L)).thenReturn(Collections.singletonList(user));
        clearInvocations(redis);
        assertDoesNotThrow(() -> budget.check(2));
        user.put("isDelete", true);
        assertEquals("USER_NOT_FOUND", assertThrows(AiCallException.class, () -> budget.check(2)).getCode());
        verifyNoInteractions(redis, values);
    }

    @Test void tokenOverflowAndNegativeUsageDoNotCharge() {
        AiCallBudget budget = budget("user");
        clearInvocations(redis);
        for (AiResult result : Arrays.asList(result(-1L, 1L), result(Long.MAX_VALUE, 1L), result(9007199254740991L, 1L))) {
            assertEquals("BUDGET_USAGE_INVALID", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result)).getCode());
        }
        env.withProperty("ai.credits.points-per-token", "9007199254740991");
        assertEquals("BUDGET_USAGE_INVALID", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1024L, 1024L))).getCode());
        verifyNoInteractions(redis, values);
    }

    @Test void multiplierMustBePositiveInteger() {
        AiCallBudget budget = budget("user");
        for (String multiplier : Arrays.asList("0", "-1", "1.5", "9007199254740992")) {
            env.withProperty("ai.credits.points-per-token", multiplier);
            assertEquals("BUDGET_CONFIG_ERROR", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1L, 1L))).getCode());
            assertEquals("BUDGET_CONFIG_ERROR", assertThrows(AiCallException.class, () -> budget.check(2)).getCode());
        }
    }

    @Test void configuredInitialPointsAreUsedOnlyForSetNx() {
        AiCallBudget budget = budget("user");
        env.withProperty("ai.credits.initial-points", "20");
        when(values.get(anyString())).thenReturn("5");
        budget.check(2);
        verify(values).setIfAbsent("ai:credits:{2}:balance", "20");
        verify(values, never()).set(anyString(), anyString());
    }

    @Test void invalidSettlementLedgerAndOverflowFailClosed() {
        AiCallBudget budget = budget("user");
        when(redis.execute(any(RedisScript.class), anyList(), eq("2"))).thenReturn(-1L, -2L, null);
        assertEquals("BUDGET_LEDGER_INVALID", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1L, 1L))).getCode());
        assertEquals("BUDGET_USAGE_INVALID", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1L, 1L))).getCode());
        assertEquals("BUDGET_UNAVAILABLE", assertThrows(AiCallException.class, () -> budget.settle(2, "call-1", result(1L, 1L))).getCode());
    }

    private AiResult result(Long input, Long output) {
        return new AiResult("正文", "stop", input, output, "provider", "model", "request-1", 1, BigDecimal.ZERO);
    }
}
