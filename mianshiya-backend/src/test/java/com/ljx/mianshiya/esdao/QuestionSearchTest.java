package com.ljx.mianshiya.esdao;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ljx.mianshiya.exception.BusinessException;
import com.ljx.mianshiya.model.dto.question.QuestionEsDTO;
import com.ljx.mianshiya.model.dto.question.QuestionQueryRequest;
import com.ljx.mianshiya.model.entity.Question;
import com.ljx.mianshiya.model.entity.QuestionBankQuestion;
import com.ljx.mianshiya.service.QuestionBankQuestionService;
import com.ljx.mianshiya.service.impl.QuestionServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.elasticsearch.core.ElasticsearchRestTemplate;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.NativeSearchQuery;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 无需启动 Spring、MySQL 或 ES，回归验证实际传入 ES 的查询。 */
class QuestionSearchTest {
    private QuestionServiceImpl service;
    private ElasticsearchRestTemplate template;
    private QuestionBankQuestionService relations;

    @BeforeEach
    void setUp() {
        // 独立Mockito测试未启动MyBatis，需显式注册Lambda列映射元数据。
        com.baomidou.mybatisplus.core.MybatisConfiguration configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        org.apache.ibatis.builder.MapperBuilderAssistant assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, "question-search-test");
        assistant.setCurrentNamespace("question-search-test");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, QuestionBankQuestion.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, Question.class);
        service = spy(new QuestionServiceImpl());
        Question approved = new Question();
        approved.setId(123L);
        approved.setReviewStatus("APPROVED");
        doReturn(Collections.singletonList(approved)).when(service).list(any(Wrapper.class));
        template = mock(ElasticsearchRestTemplate.class);
        relations = mock(QuestionBankQuestionService.class);
        org.springframework.beans.factory.ObjectProvider<ElasticsearchRestTemplate> provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(template);
        ReflectionTestUtils.setField(service, "elasticsearchTemplateProvider", provider);
        ReflectionTestUtils.setField(service, "questionBankQuestionService", relations);
        SearchHits<QuestionEsDTO> hits = mock(SearchHits.class);
        when(hits.getTotalHits()).thenReturn(23L);
        when(hits.getSearchHits()).thenReturn(Collections.emptyList());
        when(template.search(any(NativeSearchQuery.class), eq(QuestionEsDTO.class))).thenReturn(hits);
    }

    @Test
    void titleAndContentMustReachEsAndPaginationMustBePreserved() {
        QuestionQueryRequest request = new QuestionQueryRequest();
        request.setTitle("Java");
        request.setContent("线程");
        request.setSearchText("并发");
        request.setCurrent(2);
        request.setPageSize(5);
        Page<Question> page = service.searchFromEs(request);
        ArgumentCaptor<NativeSearchQuery> captor = ArgumentCaptor.forClass(NativeSearchQuery.class);
        verify(template).search(captor.capture(), eq(QuestionEsDTO.class));
        String query = captor.getValue().getQuery().toString();
        assertTrue(query.contains("Java"));
        assertTrue(query.contains("线程"));
        assertTrue(query.contains("并发"));
        assertTrue(query.contains("minimum_should_match"));
        assertEquals(1, captor.getValue().getPageable().getPageNumber());
        assertEquals(2, page.getCurrent());
        assertEquals(5, page.getSize());
        assertEquals(23, page.getTotal());
    }

    @Test
    void emptyBankMustNotFallBackToAllQuestions() {
        when(relations.list(any(Wrapper.class))).thenReturn(Collections.emptyList());
        QuestionQueryRequest request = new QuestionQueryRequest();
        request.setQuestionBankId(10L);
        assertEquals(0, service.searchFromEs(request).getTotal());
        verifyNoInteractions(template);
    }

    @Test
    void bankMustFilterByRelatedIdsInsteadOfMissingEsField() {
        QuestionBankQuestion relation = new QuestionBankQuestion();
        relation.setQuestionId(123L);
        when(relations.list(any(Wrapper.class))).thenReturn(Collections.singletonList(relation));
        QuestionQueryRequest request = new QuestionQueryRequest();
        request.setQuestionBankId(10L);
        service.searchFromEs(request);
        ArgumentCaptor<NativeSearchQuery> captor = ArgumentCaptor.forClass(NativeSearchQuery.class);
        verify(template).search(captor.capture(), eq(QuestionEsDTO.class));
        String query = captor.getValue().getQuery().toString();
        assertTrue(query.contains("123"));
        assertFalse(query.contains("questionBankId"));
    }

    @Test
    void esQueryFailureMustFallBack() {
        // setUp 已创建 spy。
        QuestionQueryRequest request = new QuestionQueryRequest();
        Page<Question> expected = new Page<>(1, 10, 7);
        when(template.search(any(NativeSearchQuery.class), eq(QuestionEsDTO.class)))
                .thenThrow(new IllegalStateException("connection unavailable"));
        doReturn(expected).when(service).searchFromDatabase(request);
        assertSame(expected, service.searchFromEs(request));
        verify(service).searchFromDatabase(request);
    }

    @Test
    void missingOrFailedClientInitializationMustFallBack() {
        // setUp 已创建 spy。
        org.springframework.beans.factory.ObjectProvider<ElasticsearchRestTemplate> provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        ReflectionTestUtils.setField(service, "elasticsearchTemplateProvider", provider);
        QuestionQueryRequest request = new QuestionQueryRequest();
        Page<Question> expected = new Page<>(1, 10, 7);
        doReturn(expected).when(service).searchFromDatabase(request);
        assertSame(expected, service.searchFromEs(request));
        when(provider.getIfAvailable()).thenThrow(new IllegalStateException("initialization failed"));
        assertSame(expected, service.searchFromEs(request));
    }

    @Test
    void databaseFailureMustNotBeSwallowed() {
        // setUp 已创建 spy。
        when(template.search(any(NativeSearchQuery.class), eq(QuestionEsDTO.class)))
                .thenThrow(new IllegalStateException("ES unavailable"));
        QuestionQueryRequest request = new QuestionQueryRequest();
        doThrow(new IllegalStateException("database unavailable")).when(service).searchFromDatabase(request);
        assertEquals("database unavailable", assertThrows(IllegalStateException.class,
                () -> service.searchFromEs(request)).getMessage());
    }

    @Test
    void approvedIdThresholdMustBoundDatabaseReadAndFallBackBeforeEs() {
        Question approved = new Question();
        approved.setId(123L);
        doReturn(Collections.nCopies(1001, approved)).when(service).list(any(Wrapper.class));
        QuestionQueryRequest request = new QuestionQueryRequest();
        Page<Question> expected = new Page<>(1, 10, 1001);
        doReturn(expected).when(service).searchFromDatabase(request);
        assertSame(expected, service.searchFromEs(request));
        ArgumentCaptor<Wrapper> wrapper = ArgumentCaptor.forClass(Wrapper.class);
        verify(service).list(wrapper.capture());
        assertTrue(wrapper.getValue().getSqlSegment().contains("LIMIT 1001"));
        verifyNoInteractions(template);
    }

    @Test
    void pendingDetailMustNotReachPublicVoEvenForItsAuthor() {
        com.ljx.mianshiya.controller.QuestionController controller = new com.ljx.mianshiya.controller.QuestionController();
        com.ljx.mianshiya.service.UserService users = mock(com.ljx.mianshiya.service.UserService.class);
        com.ljx.mianshiya.manager.CounterManager counter = mock(com.ljx.mianshiya.manager.CounterManager.class);
        javax.servlet.http.HttpServletRequest request = mock(javax.servlet.http.HttpServletRequest.class);
        com.ljx.mianshiya.model.entity.User user = new com.ljx.mianshiya.model.entity.User();
        user.setId(9L);
        when(users.getLoginUser(request)).thenReturn(user);
        ReflectionTestUtils.setField(controller, "questionService", service);
        ReflectionTestUtils.setField(controller, "userService", users);
        ReflectionTestUtils.setField(controller, "counterManager", counter);
        ReflectionTestUtils.setField(controller, "warnCount", 30);
        ReflectionTestUtils.setField(controller, "banCount", 60);
        Question question = new Question();
        question.setId(123L);
        question.setUserId(9L);
        question.setReviewStatus("PENDING");
        doReturn(question).when(service).getById(123L);
        assertThrows(BusinessException.class, () -> controller.getQuestionVOById(123L, request));
        verify(service, never()).getQuestionVO(any(), any());
    }

    @Test
    void pendingOnlyDatabaseMustNotReachEs() {
        doReturn(Collections.emptyList()).when(service).list(any(Wrapper.class));
        assertEquals(0, service.searchFromEs(new QuestionQueryRequest()).getTotal());
        verifyNoInteractions(template);
    }

    @Test
    void legacyEsDocumentMustBeReturnedOnlyFromApprovedDatabaseRow() {
        QuestionEsDTO legacy = new QuestionEsDTO();
        legacy.setId(123L);
        legacy.setAnswer("过期答案");
        org.springframework.data.elasticsearch.core.SearchHit<QuestionEsDTO> hit = mock(org.springframework.data.elasticsearch.core.SearchHit.class);
        when(hit.getContent()).thenReturn(legacy);
        SearchHits<QuestionEsDTO> hits = mock(SearchHits.class);
        when(hits.getSearchHits()).thenReturn(Collections.singletonList(hit));
        when(hits.getTotalHits()).thenReturn(1L);
        when(template.search(any(NativeSearchQuery.class), eq(QuestionEsDTO.class))).thenReturn(hits);
        Page<Question> result = service.searchFromEs(new QuestionQueryRequest());
        assertEquals("APPROVED", result.getRecords().get(0).getReviewStatus());
        assertNotEquals("过期答案", result.getRecords().get(0).getAnswer());
        assertEquals(1, result.getTotal());
    }

    @Test
    void reviewChangeMustRepageFromDatabaseRatherThanTrimEsPage() {
        Question approved = new Question();
        approved.setId(123L);
        doReturn(Collections.singletonList(approved), Collections.emptyList()).when(service).list(any(Wrapper.class));
        QuestionQueryRequest request = new QuestionQueryRequest();
        Page<Question> expected = new Page<>(1, 10, 0);
        doReturn(expected).when(service).searchFromDatabase(request);
        assertSame(expected, service.searchFromEs(request));
    }

    @Test
    void publicDatabaseQueryMustFilterReviewBeforePaginationButAdminMustNot() {
        doReturn(new Page<Question>()).when(service).page(any(Page.class), any(Wrapper.class));
        service.listPublicQuestionByPage(new QuestionQueryRequest());
        ArgumentCaptor<Wrapper> wrapper = ArgumentCaptor.forClass(Wrapper.class);
        verify(service).page(any(Page.class), wrapper.capture());
        assertTrue(wrapper.getValue().getSqlSegment().contains("reviewStatus"));
        clearInvocations(service);
        service.listQuestionByPage(new QuestionQueryRequest());
        verify(service).page(any(Page.class), wrapper.capture());
        assertFalse(wrapper.getValue().getSqlSegment().contains("reviewStatus"));
    }

    @Test
    void manualEditMustLockPreserveAnswerAndIncrementVersion() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        com.ljx.mianshiya.ai.QuestionVersionGuard guard = new com.ljx.mianshiya.ai.QuestionVersionGuard(jdbc);
        Question old = new Question();
        old.setId(123L);
        old.setContentVersion(4L);
        old.setAnswer("旧答案");
        doReturn(Collections.singletonList(old)).when(jdbc).query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq(123L));
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(123L))).thenReturn(2L);
        when(jdbc.update(contains("UPDATE question SET"), isNull(), isNull(), isNull(), eq("人工新答案"), eq(5L), isNull(), eq(123L), eq(4L))).thenReturn(1);
        Question patch = new Question();
        patch.setId(123L);
        patch.setAnswer("人工新答案");
        assertTrue(guard.updateManual(patch, 9L, 4L));
        verify(jdbc).query(contains("FOR UPDATE"), any(org.springframework.jdbc.core.RowMapper.class), eq(123L));
        verify(jdbc).update(contains("INSERT INTO question_answer_version"), eq(123L), eq(2L), eq(4L), eq("旧答案"), eq(9L), eq(9L));
        verify(jdbc).update(contains("UPDATE question SET"), isNull(), isNull(), isNull(), eq("人工新答案"), eq(5L), isNull(), eq(123L), eq(4L));
        verify(jdbc).update(contains("INSERT IGNORE INTO ai_outbox_event"),
                eq("question:manual:123:5"), eq(123L), eq(5L), eq("{\"questionId\":\"123\"}"));
        assertThrows(BusinessException.class, () -> guard.updateManual(patch, 9L, 3L));
    }

    @Test
    void invalidPaginationMustBeRejectedBeforeEs() {
        QuestionQueryRequest request = new QuestionQueryRequest();
        request.setCurrent(0);
        assertThrows(BusinessException.class, () -> service.searchFromEs(request));
        verifyNoInteractions(template);
    }
}
