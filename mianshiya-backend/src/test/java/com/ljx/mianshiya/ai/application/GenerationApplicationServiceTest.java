package com.ljx.mianshiya.ai.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ljx.mianshiya.ai.store.AiTaskStore;
import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.math.BigDecimal;
import java.util.*;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GenerationApplicationServiceTest {
    private AiTaskStore store;
    private JdbcTemplate jdbc;
    private GenerationApplicationService service;
    @BeforeEach void setup() {
        store = mock(AiTaskStore.class); jdbc = mock(JdbcTemplate.class);
        service = new GenerationApplicationService(store, jdbc, new ObjectMapper(), new MockEnvironment().withProperty("ai.enabled", "true"));
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyLong())).thenReturn(1L);
        when(store.createTask(anyLong(), anyString(), anyString(), anyString(), any(), any(), anyString(), anyInt(), anyString(), any(BigDecimal.class), anyList())).thenReturn(123L);
        when(store.task(123L)).thenReturn(map("id", 123L, "status", "QUEUED"));
    }
    private GenerationRequests.Questions request(int count) {
        GenerationRequests.Questions value = new GenerationRequests.Questions();
        value.setCount(count); value.setDescription("集合基础"); value.setDirectionCode("JAVA"); value.setQuestionBankId(1L); return value;
    }
    @Test void exposesPausedWorkerWithoutDisablingQueueSubmission() {
        assertEquals(true, service.config().get("enabled"));
        assertEquals(false, service.config().get("workerEnabled"));
        assertEquals(false, service.config().get("outboxEnabled"));
        verifyNoInteractions(store, jdbc);
    }
    @Test void exposesExplicitlyEnabledWorker() {
        GenerationApplicationService active = new GenerationApplicationService(store, jdbc, new ObjectMapper(),
                new MockEnvironment().withProperty("ai.enabled", "true").withProperty("ai.worker-enabled", "true"));
        assertEquals(true, active.config().get("workerEnabled"));
        verifyNoInteractions(store, jdbc);
    }
    @Test void submitsTwentyQuestionsWithoutCallingSdk() {
        Map<String,Object> response = service.questions(1, "test-20", request(20));
        assertEquals("123", response.get("taskId")); assertEquals("QUEUED", response.get("status"));
        verify(store).createTask(eq(1L), eq("test-20"), anyString(), eq("QUESTIONS"), eq(1L), eq("JAVA"), anyString(), eq(20), anyString(), eq(new BigDecimal("20.00")), argThat(items -> items.size() == 20));
    }
    @Test void compositionPrecreatesDependentAnswerItems() {
        GenerationRequests.Questions request = request(2); request.setGenerateAnswers(true);
        service.questions(1, "combo", request);
        verify(store).createTask(anyLong(), anyString(), anyString(), eq("QUESTIONS_WITH_ANSWERS"), any(), any(), anyString(), eq(2), anyString(), any(), argThat(items -> items.size() == 4 && items.get(1).containsKey("dependsOnSequenceNo")));
    }
    @Test void validatesQuantityDirectionBodyAndIdempotencyKey() {
        for (int count : new int[]{0, -1, 51}) assertThrows(BusinessException.class, () -> service.questions(1, "valid", request(count)));
        GenerationRequests.Questions value = request(1); value.setDirectionCode("UNKNOWN");
        assertThrows(BusinessException.class, () -> service.questions(1, "valid", value));
        assertThrows(BusinessException.class, () -> service.questions(1, null, request(1)));
        assertThrows(BusinessException.class, () -> service.questions(1, "valid", null));
        verifyNoInteractions(store);
    }
    @Test void missingBankDoesNotCreateTask() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyLong())).thenReturn(0L);
        assertThrows(BusinessException.class, () -> service.questions(1, "valid", request(1))); verifyNoInteractions(store);
    }
    @Test void disabledAiDoesNotAccessStore() {
        GenerationApplicationService disabled = new GenerationApplicationService(store,jdbc,new ObjectMapper(),new MockEnvironment());
        assertThrows(BusinessException.class, () -> disabled.questions(1,"key",request(1))); verifyNoInteractions(store);
    }
    @Test void rejectsExistingAnswerUnlessExplicitCandidateReplacement() {
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(Collections.singletonList(map("id",1L,"title","题目","answer","已有答案","contentVersion",1L)));
        GenerationRequests.Answers request = new GenerationRequests.Answers(); request.setQuestionIds(Arrays.asList(1L,1L));
        assertThrows(BusinessException.class, () -> service.answers(1,"key",request));
        request.setOverwriteExisting(true); service.answers(1,"key",request);
        verify(store).createTask(anyLong(),anyString(),anyString(),eq("ANSWERS"),isNull(),isNull(),anyString(),eq(1),anyString(),any(),argThat(items -> items.size()==1));
    }
    @Test void replaysQuestionTaskAfterBankDeletionWithoutCreatingTask() {
        service.questions(1, "replay-bank", request(1));
        String inputHash = hash("QUESTIONS:" + service.encode(map("description", "集合基础", "directionCode", "JAVA",
                "count", 1, "questionBankId", 1L, "notes", "", "generateAnswers", false, "overwriteExisting", false)));
        when(jdbc.queryForList(anyString(), eq(1L), eq("replay-bank"))).thenReturn(
                Collections.singletonList(map("id", 123L, "inputHash", inputHash, "status", "SUCCEEDED")));
        when(jdbc.queryForObject(anyString(), eq(Long.class), anyLong())).thenReturn(0L);
        clearInvocations(jdbc, store);
        GenerationRequests.Questions normalized = request(1);
        normalized.setDescription("  集合基础  "); normalized.setDirectionCode("java");
        assertEquals(map("taskId", "123", "status", "SUCCEEDED"), service.questions(1, "replay-bank", normalized));
        verify(jdbc, never()).queryForObject(anyString(), eq(Long.class), anyLong());
        verifyNoInteractions(store);
    }
    @Test void replaysAnswerTaskAfterPublishingOrDeletingQuestionWithoutReadingQuestion() {
        GenerationRequests.Answers request = new GenerationRequests.Answers();
        request.setQuestionIds(Collections.singletonList(1L));
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(
                Collections.singletonList(map("id", 1L, "title", "题目", "answer", "", "contentVersion", 1L)));
        service.answers(1, "replay-answer", request);
        String inputHash = hash("ANSWERS:" + service.encode(map("questionIds", Collections.singletonList(1L), "notes", "", "overwriteExisting", false)));
        when(jdbc.queryForList(anyString(), eq(1L), eq("replay-answer"))).thenReturn(
                Collections.singletonList(map("id", 123L, "inputHash", inputHash, "status", "SUCCEEDED")));
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(
                Collections.singletonList(map("id", 1L, "answer", "已发布答案")));
        clearInvocations(jdbc, store);
        request.setQuestionIds(Arrays.asList(1L, 1L));
        assertEquals("123", service.answers(1, "replay-answer", request).get("taskId"));
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(Collections.emptyList());
        assertEquals("123", service.answers(1, "replay-answer", request).get("taskId"));
        verify(jdbc, never()).queryForList(anyString(), anyLong());
        verifyNoInteractions(store);
    }
    @Test void rejectsConflictingIdempotencyKeyBeforeResourceValidationOrCreation() {
        when(jdbc.queryForList(anyString(), eq(1L), eq("conflict"))).thenReturn(
                Collections.singletonList(map("id", 123L, "inputHash", "different", "status", "SUCCEEDED")));
        BusinessException error = assertThrows(BusinessException.class, () -> service.questions(1, "conflict", request(1)));
        assertEquals("幂等键已用于不同请求", error.getMessage());
        GenerationRequests.Answers answers = new GenerationRequests.Answers();
        answers.setQuestionIds(Collections.singletonList(1L));
        assertThrows(BusinessException.class, () -> service.answers(1, "conflict", answers));
        verify(jdbc, never()).queryForObject(anyString(), eq(Long.class), anyLong());
        verify(jdbc, never()).queryForList(anyString(), anyLong());
        verifyNoInteractions(store);
    }
    @Test void rejectsMissingQuestionAndInvalidPagination() {
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(Collections.emptyList());
        GenerationRequests.Answers request = new GenerationRequests.Answers(); request.setQuestionIds(Collections.singletonList(8L));
        assertThrows(BusinessException.class, () -> service.answers(1,"key",request));
        assertThrows(BusinessException.class, () -> pagination(0,10));
        assertThrows(BusinessException.class, () -> pagination(1,101));
        assertThrows(BusinessException.class, () -> positive(null));
    }
}
