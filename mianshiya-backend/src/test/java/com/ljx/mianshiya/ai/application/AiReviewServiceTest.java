package com.ljx.mianshiya.ai.application;

import com.ljx.mianshiya.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import java.util.Collections;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiReviewServiceTest {
    private JdbcTemplate jdbc;
    private AiReviewService service;
    @BeforeEach void setup() {
        jdbc=mock(JdbcTemplate.class); PlatformTransactionManager transactions=mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class)); service=new AiReviewService(jdbc,transactions);
        when(jdbc.queryForList(contains("from user"), anyLong())).thenReturn(Collections.singletonList(map("id",1L)));
    }
    private GenerationRequests.Review request(long version) {
        GenerationRequests.Review value=new GenerationRequests.Review(); value.setApproved(true);value.setExpectedVersion(version);return value;
    }
    @Test void validatesBodyAndMissingPreview() {
        assertThrows(BusinessException.class,()->service.reviewQuestion(1,1,null));
        when(jdbc.queryForList(anyString(),anyLong())).thenReturn(Collections.emptyList());
        assertThrows(BusinessException.class,()->service.answer(1));
    }
    @Test void questionReviewRejectsStaleVersionAndAlreadyReviewed() {
        when(jdbc.queryForList(anyString(),anyLong())).thenReturn(Collections.singletonList(map("id",1L,"contentVersion",2L,"reviewStatus","PENDING")));
        assertThrows(BusinessException.class,()->service.reviewQuestion(1,1,request(1)));
        when(jdbc.queryForList(anyString(),anyLong())).thenReturn(Collections.singletonList(map("id",1L,"contentVersion",2L,"reviewStatus","REJECTED")));
        assertThrows(BusinessException.class,()->service.reviewQuestion(1,1,request(2)));
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void approvedQuestionPreservesContentVersionAndPublishesEvent() {
        when(jdbc.queryForList(anyString(),anyLong())).thenReturn(Collections.singletonList(map("id",1L,"contentVersion",2L,"reviewStatus","PENDING")));
        service.reviewQuestion(1,1,request(2));
        verify(jdbc).update(startsWith("update question set reviewStatus"),eq("APPROVED"),eq(1L),eq(""),eq(2L),eq(1L));
        verify(jdbc).update(startsWith("insert into ai_outbox_event"),anyString(),eq("QUESTION_REVIEWED"),eq(1L),eq(2L),anyString());
    }
    @Test void candidateApprovalProtectsExistingAnswerAndQuestionVersion() {
        when(jdbc.queryForList(contains("question_answer_version"),eq(2L))).thenReturn(Collections.singletonList(map("questionId",1L,"questionVersion",1L,"reviewStatus","PENDING","markdown","## 核心结论\n正确\n## 详细解析\n说明")));
        when(jdbc.queryForList(contains("from question where"),eq(1L))).thenReturn(Collections.singletonList(map("id",1L,"contentVersion",1L,"answer","人工答案")));
        assertThrows(BusinessException.class,()->service.reviewAnswer(2,1,request(1)));
        when(jdbc.queryForList(contains("from question where"),eq(1L))).thenReturn(Collections.singletonList(map("id",1L,"contentVersion",2L,"answer","")));
        assertThrows(BusinessException.class,()->service.reviewAnswer(2,1,request(1)));
    }
}
