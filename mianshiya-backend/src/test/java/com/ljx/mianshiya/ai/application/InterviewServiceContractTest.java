package com.ljx.mianshiya.ai.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ljx.mianshiya.ai.store.InterviewStore;
import com.ljx.mianshiya.config.InterviewConfig;
import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import java.util.function.Supplier;
import static com.ljx.mianshiya.ai.application.InterviewService.*;
import static com.ljx.mianshiya.ai.store.InterviewStore.hash;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InterviewServiceContractTest {
    private JdbcTemplate jdbc;
    private InterviewStore store;
    private InterviewService service;

    @BeforeEach void setup() {
        jdbc = mock(JdbcTemplate.class);
        store = spy(new InterviewStore(jdbc, mock(PlatformTransactionManager.class)));
        doAnswer(call -> ((Supplier<?>) call.getArgument(0)).get()).when(store).transaction(any());
        doNothing().when(store).userLock(anyLong());
        service = new InterviewService(store, new InterviewConfig(), new ObjectMapper());
    }

    private InterviewRequests.Create request() {
        InterviewRequests.Create request = new InterviewRequests.Create();
        request.setDirectionCode("JAVA"); request.setJobCode("JAVA_ENGINEER");
        request.setExperienceType("GRADUATE"); request.setDifficulty("MEDIUM");
        request.setInterviewerStyle("PROFESSIONAL"); return request;
    }

    private InterviewRequests.Event event(String type, long version) {
        InterviewRequests.Event request = new InterviewRequests.Event();
        request.setClientEventId("event-1"); request.setType(type); request.setExpectedVersion(version);
        request.setContent("解释集合"); return request;
    }

    private void rejects(String message, Runnable action) {
        assertEquals(message, assertThrows(BusinessException.class, action::run).getMessage());
    }

    @Test void validatesAllQuestionAndExperienceBoundaries() {
        rejects("INVALID_CONFIG", () -> validate(null));
        InterviewRequests.Create request = request();
        for (int count : new int[]{1, 20}) { request.setMaxQuestions(count); assertDoesNotThrow(() -> validate(request)); }
        for (Integer count : Arrays.asList(null, 0, -1, 21)) {
            request.setMaxQuestions(count); rejects("INVALID_CONFIG", () -> validate(request));
        }
        request.setMaxQuestions(10); request.setExperienceType("YEARS");
        for (Integer years : Arrays.asList(null, 0, -1, 31)) {
            request.setExperienceYears(years); rejects("INVALID_EXPERIENCE", () -> validate(request));
        }
        for (int years : new int[]{1, 30}) { request.setExperienceYears(years); assertDoesNotThrow(() -> validate(request)); }
    }

    @Test void validatesKeyLengthsReservedPrefixAndUnicodeContent() {
        assertDoesNotThrow(() -> key(String.join("", Collections.nCopies(128, "a"))));
        for (String value : Arrays.asList(null, "", "server:timeout", "a b", "事件", "a\n", String.join("", Collections.nCopies(129, "a"))))
            rejects("INVALID_IDEMPOTENCY_KEY", () -> key(value));
        String unicode = String.join("", Collections.nCopies(4000, "\uD83D\uDE00"));
        assertEquals(unicode, content(unicode));
        for (String value : Arrays.asList(null, "", " \r\n\t ", "a\u0000b", "a\u0007b", "a\u007fb", unicode + "a"))
            rejects("INVALID_CONTENT", () -> content(value));
    }

    @Test void replaysCreateBeforeQuotaLookupAndNeverExposesPrompt() {
        InterviewRequests.Create request = request();
        doReturn(map("id", 7L, "inputHash", hash(service.encode(request)), "isDelete", 0,
                "systemPromptSnapshot", "私密系统提示", "status", "CREATED"))
                .when(store).one(anyString(), eq(1L), eq("create-1"));
        Map<String,Object> result = service.create(1L, "create-1", request);
        assertEquals("7", result.get("id")); assertFalse(result.containsKey("systemPromptSnapshot"));
        verifyNoInteractions(jdbc);
    }

    @Test void rejectsChangedOrDeletedCreateReplay() {
        Map<String,Object> old = map("inputHash", "different", "isDelete", 0);
        doReturn(old).when(store).one(anyString(), eq(1L), eq("create-1"));
        rejects("IDEMPOTENCY_CONFLICT", () -> service.create(1, "create-1", request()));
        old.put("inputHash", hash(service.encode(request()))); old.put("isDelete", 1);
        rejects("IDEMPOTENCY_CONFLICT", () -> service.create(1, "create-1", request()));
        verifyNoInteractions(jdbc);
    }

    @Test void quotaPreventsCreatingOneHundredAndFirstSession() {
        doReturn(null).when(store).one(anyString(), eq(1L), eq("create-1"));
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(1L))).thenReturn(100L);
        rejects("QUOTA_EXCEEDED", () -> service.create(1, "create-1", request()));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test void invalidInputDoesNotAccessStorage() {
        rejects("INVALID_EVENT", () -> service.event(1, 2, null));
        InterviewRequests.Event request = event("MESSAGE", 0); request.setContent("  ");
        rejects("INVALID_CONTENT", () -> service.event(1, 2, request));
        request.setContent("内容"); request.setExpectedVersion(-1L);
        rejects("INVALID_EVENT", () -> service.event(1, 2, request));
        rejects("INVALID_PAGE", () -> service.list(1, 0, 10, null, null));
        rejects("INVALID_PAGE", () -> service.list(1, 1, 51, null, null));
        rejects("INVALID_STATE", () -> service.list(1, 1, 10, "UNKNOWN", null));
        verifyNoInteractions(jdbc);
    }

    @Test void replaysEventBeforeCheckingVersionStateAndExecution() {
        doReturn(map("version", 9L, "status", "ENDED")).when(store).session(1, 2, true);
        String digest = hash(service.encode(map("sessionId", "2", "type", "MESSAGE", "content", "解释集合", "expectedVersion", 1L)));
        doReturn(map("inputHash", digest, "responseSnapshot", "{\"eventId\":\"3\",\"status\":\"ACCEPTED\"}"))
                .when(store).one(anyString(), eq(1L), eq("event-1"));
        assertEquals("3", service.event(1, 2, event("MESSAGE", 1)).get("eventId"));
        verifyNoInteractions(jdbc);
    }

    @Test void rejectsVersionStateAndActiveTurnBeforeExecution() {
        Map<String,Object> room = map("version", 2L, "status", "IN_PROGRESS", "activeJobId", null);
        doReturn(room).when(store).session(1, 2, true);
        doReturn(null).when(store).one(anyString(), eq(1L), eq("event-1"));
        rejects("VERSION_CONFLICT", () -> service.event(1, 2, event("MESSAGE", 1)));
        rejects("INVALID_STATE", () -> service.event(1, 2, event("START", 2)));
        room.put("activeJobId", 3L);
        rejects("TURN_IN_PROGRESS", () -> service.event(1, 2, event("MESSAGE", 2)));
        verifyNoInteractions(jdbc);
    }

    @Test void unknownRetryRequiresExplicitCostConfirmation() {
        doReturn(map("status", "ENDED")).when(store).session(1, 2, true);
        doReturn(null).when(store).one(anyString(), eq(1L), eq("retry-1"));
        doReturn(map("status", "UNKNOWN", "jobType", "REPORT", "outputState", "NONE", "attemptCount", 1, "maxAttempts", 3))
                .when(store).one(anyString(), eq(3L), eq(2L));
        rejects("UNKNOWN_COST_CONFIRMATION_REQUIRED", () -> service.retry(1, 2, 3, "retry-1", false));
        verifyNoInteractions(jdbc);
    }

    @Test void businessErrorsNeverEchoPrivateUpstreamDetails() {
        InterviewApiExceptionHandler handler = new InterviewApiExceptionHandler();
        for (String message : Arrays.asList(null, "SQL包含候选人的私密回答", "secret@example.invalid", "INVALID_CONFIG\n私密正文")) {
            com.ljx.mianshiya.common.BaseResponse<?> response = handler.business(new BusinessException(40000, message));
            assertEquals(40000, response.getCode());
            assertEquals("INTERVIEW_OPERATION_FAILED", response.getMessage()); assertNull(response.getData());
        }
        assertEquals("INVALID_CONFIG", handler.business(new BusinessException(40000, "INVALID_CONFIG")).getMessage());
        assertEquals("AI_UNAVAILABLE", handler.business(new BusinessException(40000, "AI_UNAVAILABLE: 私密配置")).getMessage());
    }

    @Test void malformedErrorsNeverEchoRequestBody() {
        com.ljx.mianshiya.common.BaseResponse<?> response = new InterviewApiExceptionHandler()
                .malformed(new IllegalArgumentException("JSON正文：私密面试回答"));
        assertEquals(40000, response.getCode());
        assertEquals("请求参数类型或JSON格式无效", response.getMessage()); assertNull(response.getData());
    }

    @Test void unexpectedErrorsReturnSafeSystemMessage() {
        com.ljx.mianshiya.common.BaseResponse<?> response = new InterviewApiExceptionHandler()
                .unexpected(new IllegalStateException("数据库SQL与私密面试回答"));
        assertEquals(50000, response.getCode());
        assertEquals("面试操作暂不可用，请保留原请求后重试", response.getMessage()); assertNull(response.getData());
    }

    @Test void messagesUseOwnerAndCommittedNonSystemFilterAndSafeCursor() {
        doReturn(map("id", 2L)).when(store).session(1, 2, false);
        List<Map<String,Object>> rows = new ArrayList<>();
        rows.add(map("id", 5L, "seq", 10L, "role", "USER", "content", "回答", "inputHash", "私密摘要"));
        rows.add(map("id", 6L, "seq", 11L, "role", "ASSISTANT", "content", "追问"));
        when(jdbc.queryForList(contains("role<>'SYSTEM' AND contentStatus='COMMITTED'"), eq(2L), eq(1L), eq(9L), eq(2))).thenReturn(rows);
        Map<String,Object> result = service.messages(1, 2, 9, 1);
        assertEquals(true, result.get("hasMore")); assertEquals(10L, result.get("nextSeq"));
        List<?> messages = (List<?>) result.get("messages"); assertEquals(1, messages.size());
        Map<?,?> message = (Map<?,?>) messages.get(0);
        assertEquals("5", message.get("id")); assertFalse(message.containsKey("inputHash"));
    }
}
