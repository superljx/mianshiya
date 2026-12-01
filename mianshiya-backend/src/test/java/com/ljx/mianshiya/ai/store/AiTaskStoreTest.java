package com.ljx.mianshiya.ai.store;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiTaskStoreTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private AiTaskStore store() {
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return new AiTaskStore(jdbc, manager);
    }
    @Test void sameIdempotencyReturnsOriginalTaskWithoutInsert() {
        Map<String, Object> old = new HashMap<>(); old.put("id", 42L); old.put("inputHash", "hash");
        when(jdbc.queryForList(contains("WHERE adminId=? AND idempotencyKey=?"), eq(1L), eq("key"))).thenReturn(Collections.singletonList(old));
        long result = store().createTask(1L,"key","hash","QUESTIONS",2L,"JAVA","{}",1,"v1",BigDecimal.ONE,Collections.emptyList());
        assertEquals(42L, result);
        verify(manager).commit(any());
    }
    @Test void changedRequestCannotReuseIdempotencyKey() {
        Map<String, Object> old = new HashMap<>(); old.put("id", 42L); old.put("inputHash", "old");
        when(jdbc.queryForList(contains("WHERE adminId=? AND idempotencyKey=?"), eq(1L), eq("key"))).thenReturn(Collections.singletonList(old));
        assertThrows(com.ljx.mianshiya.exception.BusinessException.class, () -> store().createTask(1L,"key","new","QUESTIONS",2L,"JAVA","{}",1,"v1",BigDecimal.ONE,Collections.emptyList()));
        verify(manager).rollback(any());
    }
    @Test void lostFenceCannotPersistOutput() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        assertThrows(IllegalStateException.class, () -> store().saveOutput(1,3,"old-worker","answer"));
    }
    @Test void lostLeaseStopsHeartbeat() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        assertFalse(store().heartbeat(1,3,"old-worker",90));
    }
    @Test void batchDoesNotClaimWhenQueueIsEmpty() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(Collections.emptyList());
        assertTrue(store().claimBatch("worker", 180, 5).isEmpty());
    }
    @Test void batchOutputCountMismatchCannotPartiallySave() {
        assertThrows(IllegalArgumentException.class, () -> store().saveBatchOutput(Collections.singletonList(new HashMap<>()), Collections.emptyList(), "worker"));
        verify(manager, never()).commit(any());
    }
    @Test void persistsQuestionWithLocalDateTimeLeaseAndDependentAnswer() {
        assertQuestionPersistence(java.time.LocalDateTime.now().plusMinutes(3));
    }
    @Test void persistsQuestionWithTimestampLease() {
        assertQuestionPersistence(new java.sql.Timestamp(System.currentTimeMillis() + 180000));
    }
    private void assertQuestionPersistence(Object leaseUntil) {
        Map<String,Object> task = new HashMap<>();
        task.put("id", 7L); task.put("adminId", 5L); task.put("questionBankId", 22L);
        task.put("cancelRequested", 0); task.put("inputSnapshot", "{}"); task.put("directionCode", "PYTHON");
        Map<String,Object> item = new HashMap<>();
        item.put("id", 8L); item.put("taskId", 7L); item.put("version", 1L);
        item.put("leaseOwner", "worker"); item.put("status", "RUNNING");
        item.put("leaseUntil", leaseUntil); item.put("itemType", "QUESTION"); item.put("outputContent", "Python生成器是什么？");
        when(jdbc.queryForList(contains("FROM ai_generation_item WHERE id=?"), eq(8L))).thenReturn(Collections.singletonList(item));
        when(jdbc.queryForList(contains("leaseUntil>NOW() FOR UPDATE"), eq(8L), eq(1L), eq("worker"))).thenReturn(Collections.singletonList(item));
        when(jdbc.queryForList(contains("FROM ai_generation_task WHERE id=? FOR UPDATE"), eq(7L))).thenReturn(Collections.singletonList(task));
        when(jdbc.queryForList(contains("FROM user WHERE"), eq(5L))).thenReturn(Collections.singletonList(task));
        when(jdbc.queryForList(contains("FROM question_bank WHERE"), eq(22L))).thenReturn(Collections.singletonList(task));
        when(jdbc.queryForObject(contains("SELECT COUNT(*) FROM question q"), eq(Long.class), eq(22L), anyString(), anyString())).thenReturn(0L);
        when(jdbc.update(any(org.springframework.jdbc.core.PreparedStatementCreator.class), any(org.springframework.jdbc.support.KeyHolder.class)))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.support.KeyHolder holder = invocation.getArgument(1);
                    holder.getKeyList().add(Collections.singletonMap("GENERATED_KEY", 99L));
                    return 1;
                });
        store().persistResult(8L, 1L, "worker", "[\"Python\"]");
        verify(jdbc).queryForList(contains("leaseUntil>NOW() FOR UPDATE"), eq(8L), eq(1L), eq("worker"));
        verify(jdbc).update(contains("INSERT INTO question_bank_question"), eq(22L), eq(99L), eq(5L));
        verify(jdbc).update(contains("WHERE dependsOnItemId=?"), eq(99L), anyString(), eq(8L));
        verify(manager).commit(any());
    }
    @Test void invalidDatabaseLeaseRollsBackBeforeCreatingQuestion() {
        Map<String,Object> initial = new HashMap<>(); initial.put("taskId", 7L);
        Map<String,Object> task = new HashMap<>(); task.put("cancelRequested", 0);
        when(jdbc.queryForList(contains("FROM ai_generation_item WHERE id=?"), eq(8L))).thenReturn(Collections.singletonList(initial));
        when(jdbc.queryForList(contains("FROM ai_generation_task WHERE id=? FOR UPDATE"), eq(7L))).thenReturn(Collections.singletonList(task));
        assertThrows(IllegalStateException.class, () -> store().persistResult(8L, 1L, "worker", "[]"));
        verify(jdbc, never()).update(any(org.springframework.jdbc.core.PreparedStatementCreator.class), any(org.springframework.jdbc.support.KeyHolder.class));
        verify(manager).rollback(any());
    }
    @Test void paginationCapsPageSize() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(Collections.emptyList());
        Map<String, Object> page = store().pageTasks(0,500,null,null);
        assertEquals(1L,page.get("current")); assertEquals(100L,page.get("size"));
    }
}
