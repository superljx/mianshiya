package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.ai.core.AiCallException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiCallBudgetTest {
    @Test void redisFailureDoesNotBypassBudget() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class, invocation -> { throw new IllegalStateException("不可用"); });
        AiCallBudget budget = new AiCallBudget(redis, new MockEnvironment());
        AiCallException failure = assertThrows(AiCallException.class, () -> budget.reserve(task()));
        assertEquals("BUDGET_UNAVAILABLE", failure.getCode());
        assertTrue(failure.isRetryable());
    }
    @Test void missingReservationStopsPaidCalls() {
        AiCallBudget budget = new AiCallBudget(mock(StringRedisTemplate.class), new MockEnvironment());
        Map<String, Object> task = task(); task.put("reservedCost", BigDecimal.ZERO);
        AiCallException failure = assertThrows(AiCallException.class, () -> budget.reserve(task));
        assertEquals("BUDGET_CONFIG_ERROR", failure.getCode());
        assertFalse(failure.isRetryable());
    }
    private Map<String, Object> task() {
        Map<String, Object> task = new HashMap<>(); task.put("id",1L); task.put("adminId",2L); task.put("reservedCost",new BigDecimal("3")); return task;
    }
}
