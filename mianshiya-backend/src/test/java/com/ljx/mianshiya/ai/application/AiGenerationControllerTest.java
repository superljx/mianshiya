package com.ljx.mianshiya.ai.application;

import com.ljx.mianshiya.ai.store.AiTaskStore;
import com.ljx.mianshiya.controller.AiGenerationController;
import com.ljx.mianshiya.model.entity.User;
import com.ljx.mianshiya.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.servlet.http.HttpServletRequest;
import java.util.Collections;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.map;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** MVC协议测试不装载Sa-Token拦截器；角色鉴权另需真实应用验收，不能以本测试代替。 */
class AiGenerationControllerTest {
    private GenerationApplicationService app;
    private AiTaskStore store;
    private AiReviewService review;
    private MockMvc mvc;
    @BeforeEach void setup() {
        app=mock(GenerationApplicationService.class); store=mock(AiTaskStore.class); review=mock(AiReviewService.class);
        UserService users=mock(UserService.class); User user=new User(); user.setId(1L);
        when(users.getLoginUser(any(HttpServletRequest.class))).thenReturn(user);
        mvc= MockMvcBuilders.standaloneSetup(new AiGenerationController(app,store,review,users)).setControllerAdvice(new AiApiExceptionHandler()).build();
    }
    @Test void configurationAndBothSubmissionRoutes() throws Exception {
        when(app.config()).thenReturn(map("enabled",false));
        mvc.perform(get("/ai/generation/config")).andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false));
        when(app.questions(eq(1L),eq("q-key"),any())).thenReturn(map("taskId","9007199254740993","status","QUEUED"));
        mvc.perform(post("/ai/generation/questions").header("Idempotency-Key","q-key").contentType("application/json").content("{\"count\":20}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.taskId").value("9007199254740993"));
        when(app.answers(eq(1L),eq("a-key"),any())).thenReturn(map("taskId","2","status","QUEUED"));
        mvc.perform(post("/ai/generation/answers").header("Idempotency-Key","a-key").contentType("application/json").content("{\"questionIds\":[\"1\"]}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.taskId").value("2"));
    }
    @Test void pagesAndDetailsDoNotExposeSnapshotAndPreserveLongIds() throws Exception {
        when(store.task(1)).thenReturn(map("id",9007199254740993L,"status","QUEUED","inputSnapshot","secret","leaseOwner","node"));
        mvc.perform(get("/ai/generation/tasks/1")).andExpect(jsonPath("$.data.id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.inputSnapshot").doesNotExist()).andExpect(jsonPath("$.data.leaseOwner").doesNotExist());
        when(store.pageTasks(1,10,null,null)).thenReturn(map("records",Collections.singletonList(map("id",1L,"status","QUEUED")),"total",1,"current",1,"size",10));
        mvc.perform(get("/ai/generation/tasks")).andExpect(jsonPath("$.data.total").value(1));
        when(store.pageItems(1,1,20)).thenReturn(map("records",Collections.singletonList(map("id",2L,"itemType","ANSWER","inputSnapshot","secret")),"total",1,"current",1,"size",20));
        mvc.perform(get("/ai/generation/tasks/1/items")).andExpect(jsonPath("$.data.records[0].id").value("2"))
                .andExpect(jsonPath("$.data.records[0].inputSnapshot").doesNotExist());
    }
    @Test void cancelAndRetryInvokeStore() throws Exception {
        mvc.perform(post("/ai/generation/tasks/1/cancel")).andExpect(jsonPath("$.data").value(true));
        mvc.perform(post("/ai/generation/tasks/1/retry")).andExpect(jsonPath("$.data").value(true));
        verify(store).cancel(1); verify(store).retry(1);
    }
    @Test void previewAndReviewRoutes() throws Exception {
        when(review.question(1)).thenReturn(map("id",1L,"title","题目","contentVersion",1));
        when(review.answer(2)).thenReturn(map("id",2L,"markdown","## 核心结论","questionVersion",1));
        mvc.perform(get("/ai/generation/questions/1")).andExpect(jsonPath("$.data.title").value("题目"));
        mvc.perform(get("/ai/generation/answers/2")).andExpect(jsonPath("$.data.markdown").value("## 核心结论"));
        String body="{\"approved\":true,\"expectedVersion\":1}";
        mvc.perform(post("/ai/generation/questions/1/review").contentType("application/json").content(body)).andExpect(jsonPath("$.data").value(true));
        mvc.perform(post("/ai/generation/answers/2/review").contentType("application/json").content(body)).andExpect(jsonPath("$.data").value(true));
        verify(review).reviewQuestion(eq(1L),eq(1L),any()); verify(review).reviewAnswer(eq(2L),eq(1L),any());
    }
    @Test void invalidTypesPaginationAndStatusReturnParameterError() throws Exception {
        mvc.perform(get("/ai/generation/tasks/abc")).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(get("/ai/generation/tasks?pageSize=101")).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(get("/ai/generation/tasks?status=HACK")).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(post("/ai/generation/questions").contentType("application/json").content("{")) .andExpect(jsonPath("$.code").value(40000));
    }
    @Test void databaseFailuresAreSanitized() throws Exception {
        when(store.task(1)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("password=secret"));
        mvc.perform(get("/ai/generation/tasks/1")).andExpect(jsonPath("$.code").value(50001))
                .andExpect(jsonPath("$.message").value("AI操作暂不可用，请稍后重试"));
    }
}
