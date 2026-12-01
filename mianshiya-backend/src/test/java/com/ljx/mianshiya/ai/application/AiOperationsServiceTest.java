package com.ljx.mianshiya.ai.application;

import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiOperationsServiceTest {
    @Test void statisticsRejectsUnboundedWindowAndSupportsEmptyData() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        AiOperationsService service=new AiOperationsService(jdbc,new MockEnvironment());
        assertThrows(BusinessException.class,()->service.statistics(0));
        assertThrows(BusinessException.class,()->service.statistics(91));
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForObject(anyString(),eq(Long.class),anyInt())).thenReturn(0L);
        assertEquals(7,service.statistics(7).get("days"));
        assertNull(service.statistics(7).get("p95LatencyMs"));
    }
    @Test void disabledMonitorDoesNotReadDatabase() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);new AiOperationsService(jdbc,new MockEnvironment()).monitor();verifyNoInteractions(jdbc);
    }
}
