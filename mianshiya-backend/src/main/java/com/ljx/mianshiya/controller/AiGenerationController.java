package com.ljx.mianshiya.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.ljx.mianshiya.ai.application.*;
import com.ljx.mianshiya.ai.store.AiTaskStore;
import com.ljx.mianshiya.common.*;
import com.ljx.mianshiya.constant.UserConstant;
import com.ljx.mianshiya.service.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import javax.servlet.http.HttpServletRequest;
import java.util.*;
import static com.ljx.mianshiya.ai.application.GenerationApplicationService.*;

/** AI 管理员统一入口。所有路径均由后端角色校验，敏感快照不通过查询接口返回。 */
@RestController
@RequestMapping("/ai/generation")
@SaCheckRole(UserConstant.ADMIN_ROLE)
public class AiGenerationController {
    private final GenerationApplicationService application;
    private final AiTaskStore store;
    private final AiReviewService review;
    private final UserService users;
    @org.springframework.beans.factory.annotation.Autowired
    private AiOperationsService operations;
    private static final Set<String> TASK_FIELDS = fields("id,taskType,adminId,questionBankId,directionCode,status,targetCount,succeededCount,failedCount,estimatedCost,reservedCost,currency,cancelRequested,errorCode,errorMessage,createTime,updateTime,startedAt,finishedAt,stageCounts");
    private static final Set<String> ITEM_FIELDS = fields("id,taskId,itemType,sequenceNo,questionId,questionVersion,answerVersionId,status,attemptCount,errorCode,errorMessage,createTime,updateTime");

    public AiGenerationController(GenerationApplicationService application, AiTaskStore store,
                                  AiReviewService review, UserService users) {
        this.application = application; this.store = store; this.review = review; this.users = users;
    }
    @GetMapping("/config")
    public BaseResponse<Map<String, Object>> config() { return ResultUtils.success(application.config()); }

    @GetMapping("/statistics")
    public BaseResponse<Map<String,Object>> statistics(@RequestParam(defaultValue="7") int days) {
        return ResultUtils.success(operations.statistics(days));
    }

    @PostMapping("/questions") @ResponseStatus(HttpStatus.ACCEPTED)
    public BaseResponse<Map<String, Object>> questions(@RequestHeader(value="Idempotency-Key", required=false) String key,
            @RequestBody(required=false) GenerationRequests.Questions body, HttpServletRequest request) {
        return ResultUtils.success(application.questions(users.getLoginUser(request).getId(), key, body));
    }
    @PostMapping("/answers") @ResponseStatus(HttpStatus.ACCEPTED)
    public BaseResponse<Map<String, Object>> answers(@RequestHeader(value="Idempotency-Key", required=false) String key,
            @RequestBody(required=false) GenerationRequests.Answers body, HttpServletRequest request) {
        return ResultUtils.success(application.answers(users.getLoginUser(request).getId(), key, body));
    }
    @GetMapping("/tasks")
    public BaseResponse<Map<String, Object>> tasks(@RequestParam(defaultValue="1") long current,
            @RequestParam(defaultValue="10") long pageSize, @RequestParam(required=false) String status,
            @RequestParam(required=false) String taskType) {
        pagination(current, pageSize);
        optionalEnum(status, "QUEUED,RUNNING,SUCCEEDED,PARTIAL_FAILED,FAILED,CANCELED");
        optionalEnum(taskType, "QUESTIONS,ANSWERS,QUESTIONS_WITH_ANSWERS");
        return ResultUtils.success(page(store.pageTasks(current, pageSize, status, taskType), TASK_FIELDS));
    }
    @GetMapping("/tasks/{id}")
    public BaseResponse<Map<String, Object>> task(@PathVariable Long id) {
        return ResultUtils.success(safe(store.task(positive(id)), TASK_FIELDS));
    }
    @GetMapping("/tasks/{id}/items")
    public BaseResponse<Map<String, Object>> items(@PathVariable Long id, @RequestParam(defaultValue="1") long current,
            @RequestParam(defaultValue="20") long pageSize) {
        positive(id); pagination(current, pageSize); store.task(id);
        return ResultUtils.success(page(store.pageItems(id, current, pageSize), ITEM_FIELDS));
    }
    @PostMapping("/tasks/{id}/cancel")
    public BaseResponse<Boolean> cancel(@PathVariable Long id) { store.cancel(positive(id)); return ResultUtils.success(true); }
    @PostMapping("/tasks/{id}/retry")
    public BaseResponse<Boolean> retry(@PathVariable Long id) { store.retry(positive(id)); return ResultUtils.success(true); }
    @GetMapping("/questions/{id}")
    public BaseResponse<Map<String, Object>> question(@PathVariable Long id) {
        return ResultUtils.success(safe(review.question(positive(id)), fields("id,title,content,contentVersion,reviewStatus")));
    }
    @GetMapping("/answers/{id}")
    public BaseResponse<Map<String, Object>> answer(@PathVariable Long id) {
        return ResultUtils.success(safe(review.answer(positive(id)), fields("id,questionId,versionNo,questionVersion,markdown,reviewStatus")));
    }
    @PostMapping("/questions/{id}/review")
    public BaseResponse<Boolean> questionReview(@PathVariable Long id, @RequestBody(required=false) GenerationRequests.Review body,
                                               HttpServletRequest request) {
        review.reviewQuestion(positive(id), users.getLoginUser(request).getId(), body); return ResultUtils.success(true);
    }
    @PostMapping("/answers/{id}/review")
    public BaseResponse<Boolean> answerReview(@PathVariable Long id, @RequestBody(required=false) GenerationRequests.Review body,
                                            HttpServletRequest request) {
        review.reviewAnswer(positive(id), users.getLoginUser(request).getId(), body); return ResultUtils.success(true);
    }
    private static Set<String> fields(String value) { return new HashSet<>(Arrays.asList(value.split(","))); }
    private static void optionalEnum(String value, String allowed) {
        if (value != null && !value.isEmpty() && !fields(allowed).contains(value)) fail("筛选枚举无效");
    }
    private static Map<String, Object> safe(Map<String, Object> input, Set<String> allowed) {
        Map<String, Object> output = new LinkedHashMap<>();
        input.forEach((key, value) -> {
            if (allowed.contains(key)) output.put(key, value != null && (key.equals("id") || key.endsWith("Id")) ? String.valueOf(value) : value);
        });
        return output;
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> page(Map<String, Object> input, Set<String> fields) {
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) input.get("records")) records.add(safe(row, fields));
        return map("records", records, "total", input.get("total"), "current", input.get("current"), "size", input.get("size"));
    }
}
