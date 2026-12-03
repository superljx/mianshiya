package com.ljx.mianshiya.ai.store;

import com.ljx.mianshiya.ai.application.InterviewService;
import com.ljx.mianshiya.config.InterviewConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** No Spring context, database, Redis or supplier requests are started. */
class InterviewStoreProxyTest {
    @Test void repositoryProxyDelegatesJdbcAccessToInitializedTarget() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        InterviewStore target = new InterviewStore(jdbc, mock(PlatformTransactionManager.class));
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        InterviewStore proxy = (InterviewStore) factory.getProxy();

        assertNotSame(target, proxy);
        assertSame(jdbc, proxy.jdbc());
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(Collections.emptyList());

        InterviewService service = new InterviewService(proxy, new InterviewConfig(), new ObjectMapper());
        assertDoesNotThrow(() -> service.list(1L, 1, 20, null, null));
    }
}
