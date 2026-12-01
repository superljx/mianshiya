package com.ljx.mianshiya.ai.worker;

import com.ljx.mianshiya.ai.core.*;
import com.ljx.mianshiya.ai.store.*;
import com.ljx.mianshiya.config.AiConfig;
import com.ljx.mianshiya.manager.AiManager;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.util.*;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.map;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GenerationWorkerTest {
    @Test void disabledWorkerDoesNotClaimOrCallSdk() {
        AiTaskStore store=mock(AiTaskStore.class); AiManager manager=mock(AiManager.class);
        GenerationWorker worker=worker(store,manager);
        try { worker.tick(); verifyNoInteractions(store,manager); } finally { worker.stop(); }
    }
    @Test void recoveredOutputPersistsWithoutPayingAgain() {
        AiTaskStore store=mock(AiTaskStore.class); AiManager manager=mock(AiManager.class);
        GenerationWorker worker=worker(store,manager);
        Map<String,Object> item=map("id",1L,"version",2L,"itemType","QUESTION","outputContent","什么是HashMap？",
                "task",map("id",3L,"status","RUNNING","inputSnapshot","{\"description\":\"集合\"}","directionCode","JAVA"));
        try {
            worker.execute(item); verify(store).persistResult(eq(1L),eq(2L),anyString(),eq("[\"Java\"]"));
            verifyNoInteractions(manager);
        } finally { worker.stop(); }
    }
    @Test void invalidOutputIsRetriedWithinPersistentAttemptBudget() {
        AiTaskStore store=mock(AiTaskStore.class); AiManager manager=mock(AiManager.class);
        when(store.heartbeat(anyLong(),anyLong(),anyString(),anyInt())).thenReturn(true);
        when(manager.generate(anyString(),anyString(),anyString())).thenThrow(new AiCallException("INVALID_OUTPUT",true,null));
        GenerationWorker worker=worker(store,manager);
        Map<String,Object> item=map("id",1L,"version",2L,"itemType","QUESTION","task",map("id",3L,"status","RUNNING","promptVersion","v1","inputSnapshot","{\"description\":\"集合\"}","directionCode","JAVA"));
        try { worker.execute(item); verify(store).fail(eq(1L),eq(2L),anyString(),eq("INVALID_OUTPUT"),eq(true),isNull()); }
        finally { worker.stop(); }
    }
    @Test void batchGeneratesOnceAndTemporarilyStoresAllOutputs() {
        AiTaskStore store=mock(AiTaskStore.class); AiManager manager=mock(AiManager.class);
        when(manager.generate(anyString(),anyString(),anyString())).thenReturn(new AiResult(
                "1. 什么是HashMap？\n2. 什么是ArrayList？","stop",10L,20L,"mock","mock","request",1L,null));
        Map<String,Object> task=map("id",3L,"status","RUNNING","promptVersion","v1","inputSnapshot","{\"description\":\"集合\"}","directionCode","JAVA");
        List<Map<String,Object>> batch=Arrays.asList(map("id",1L,"version",1L,"itemType","QUESTION","task",task),map("id",2L,"version",1L,"itemType","QUESTION","task",task));
        GenerationWorker worker=worker(store,manager);
        try {
            worker.executeBatch(batch);
            verify(manager,times(1)).generate(eq("QUESTION"),anyString(),anyString());
            verify(store).saveBatchOutput(eq(batch),eq(Arrays.asList("什么是HashMap？","什么是ArrayList？")),anyString());
            verify(store,times(2)).persistResult(anyLong(),anyLong(),anyString(),eq("[\"Java\"]"));
        } finally { worker.stop(); }
    }
    private GenerationWorker worker(AiTaskStore store,AiManager manager) {
        return new GenerationWorker(store,manager,new PromptRegistry(),new OutputValidator(),mock(AiCallBudget.class),
                mock(JdbcTemplate.class),new MockEnvironment(),new AiConfig(),mock(StringRedisTemplate.class));
    }
}
