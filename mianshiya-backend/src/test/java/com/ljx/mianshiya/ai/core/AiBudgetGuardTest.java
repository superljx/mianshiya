package com.ljx.mianshiya.ai.core;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiBudgetGuardTest {
    @Test void failsClosedOnRedisFailure() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any())).thenThrow(new IllegalStateException("Redis不可用"));
        AiBudgetGuard guard = new AiBudgetGuard(redis);
        AiCallException error = assertThrows(AiCallException.class, () -> guard.reserve("admin:1", BigDecimal.ONE, BigDecimal.TEN, 3600));
        assertEquals("BUDGET_UNAVAILABLE", error.getCode());
        assertFalse(error.getMessage().contains("Redis"));
    }

    @Test void rejectsQuotaWithoutCallingProvider() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any())).thenReturn(0L);
        AiBudgetGuard guard = new AiBudgetGuard(redis);
        assertEquals("BUDGET_EXCEEDED", assertThrows(AiCallException.class,
                () -> guard.reserve("admin:1", BigDecimal.ONE, BigDecimal.TEN, 3600)).getCode());
    }

    @Test void rejectsNegativeAmountsBeforeRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        AiBudgetGuard guard = new AiBudgetGuard(redis);
        assertThrows(IllegalArgumentException.class, () -> guard.reserve("admin:1", new BigDecimal("-1"), BigDecimal.TEN, 3600));
        verifyNoInteractions(redis);
    }
}
