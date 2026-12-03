package com.ljx.mianshiya.controller;

import com.ljx.mianshiya.ai.application.InterviewService;
import com.ljx.mianshiya.ai.application.InterviewRequests;
import com.ljx.mianshiya.common.*;
import com.ljx.mianshiya.service.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * 模拟面试接口。实际前缀 /api/ai/interviews（/api来自context-path）。所有接口必须携带现有登录Cookie。
 * 不传userId，后端从登录态取得；只能访问本人房间。响应统一为BaseResponse(code/data/message)。
 * 创建与重试必须提供Idempotency-Key（建议UUID）；同一请求网络重发保持原key，下一次主动操作换新key。
 * 典型流程：config → create → detail取version → START → 轮询job/messages/detail → MESSAGE → END → report。
 * START/MESSAGE/END的幂等键位于body.clientEventId，而不是请求头；异步受理HTTP 202不代表生成成功。
 */
@RestController
@RequestMapping("/ai/interviews")
public class InterviewController {
    private final InterviewService service;
    private final UserService users;

    public InterviewController(InterviewService service, UserService users) {
        this.service = service;
        this.users = users;
    }

    private long user(HttpServletRequest request) {
        return users.getLoginUser(request).getId();
    }

    /** GET /config：无参数。返回开关、方向/岗位、经验/难度/风格选项及长度限制。 */
    @GetMapping("/config")
    public BaseResponse<Map<String, Object>> config(HttpServletRequest request) {
        user(request);
        return ResultUtils.success(service.config());
    }

    /**
     * POST /：Header Idempotency-Key必填；Content-Type: application/json。
     * 示例body：{"directionCode":"JAVA","jobCode":"JAVA_ENGINEER","experienceType":"GRADUATE",
     * "experienceYears":null,"difficulty":"MEDIUM","interviewerStyle":"PROFESSIONAL","maxQuestions":5}。
     * 方向JAVA/PYTHON/JAVASCRIPT/DATABASE/ALGORITHM；jobCode=方向_ENGINEER。
     * 经验GRADUATE时years=null；YEARS时years=1..30。难度EASY/MEDIUM/HARD；风格FRIENDLY/PROFESSIONAL/STRICT。
     * maxQuestions=1..20，省略默认10。返回房间id、version、状态；创建不调用模型。
     */
    @PostMapping
    public BaseResponse<Map<String, Object>> create(@RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody InterviewRequests.Create body, HttpServletRequest request) {
        return ResultUtils.success(service.create(user(request), key, body));
    }

    /** GET /?current=1&pageSize=20&status=ENDED&directionCode=JAVA。query均可省略。
     * current=1..1000；pageSize=1..50；status=CREATED/IN_PROGRESS/ENDING/ENDED；方向同创建。返回records/total。
     */
    @GetMapping
    public BaseResponse<Map<String, Object>> list(@RequestParam(defaultValue = "1") int current, @RequestParam(defaultValue = "20") int pageSize, @RequestParam(required = false) String status, @RequestParam(required = false) String directionCode, HttpServletRequest request) {
        return ResultUtils.success(service.list(user(request), current, pageSize, status, directionCode));
    }

    /** GET /{id}：路径id=房间ID；无body。返回最新version、activeJobId、reportJobId、reportStatus等。 */
    @GetMapping("/{id}")
    public BaseResponse<Map<String, Object>> detail(@PathVariable long id, HttpServletRequest request) {
        return ResultUtils.success(service.detail(user(request), id));
    }

    /** GET /{id}/messages?afterSeq=0&limit=50。afterSeq>=0，limit=1..50，均可省略。
     * 返回messages/hasMore/nextSeq；后续请求afterSeq=上次nextSeq，不是消息ID。不返回SYSTEM消息。
     */
    @GetMapping("/{id}/messages")
    public BaseResponse<Map<String, Object>> messages(@PathVariable long id, @RequestParam(defaultValue = "0") long afterSeq, @RequestParam(defaultValue = "50") int limit, HttpServletRequest request) {
        return ResultUtils.success(service.messages(user(request), id, afterSeq, limit));
    }

    /**
     * POST /{id}/events：JSON body，clientEventId=本次操作UUID，expectedVersion=最近detail.version。
     * 开始：{"clientEventId":"uuid-start","type":"START","expectedVersion":0}。
     * 回答：{"clientEventId":"uuid-answer","type":"MESSAGE","expectedVersion":2,"content":"我的回答"}。
     * 结束：{"clientEventId":"uuid-end","type":"END","expectedVersion":4}。
     * 示例version仅示意，必须取实际值。MESSAGE正文trim后1..4000码点且UTF-8<=16000字节。
     * START仅CREATED；MESSAGE仅IN_PROGRESS且无未完成作业。END允许陈旧version，结束后异步生成报告。
     * 返回eventId/jobId/version/acceptedSeq；轮询jobId直至SUCCEEDED/FAILED/UNKNOWN，不要重复发送回答。
     */
    @PostMapping("/{id}/events")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public BaseResponse<Map<String, Object>> event(@PathVariable long id, @RequestBody InterviewRequests.Event body, HttpServletRequest request) {
        return ResultUtils.success(service.event(user(request), id, body));
    }

    /** POST /{id}/heartbeat：无需body，仅前台可见时约20秒发送一次；不等于回答，不延长总时限。 */
    @PostMapping("/{id}/heartbeat")
    public BaseResponse<Map<String, Object>> heartbeat(@PathVariable long id, HttpServletRequest request) {
        return ResultUtils.success(service.heartbeat(user(request), id));
    }

    /** GET /{id}/jobs/{jobId}：id为房间ID，jobId取events响应或detail.activeJobId/reportJobId。
     * 无body。返回status/errorCode/outputState/attemptCount/maxAttempts/remainingAttempts/retryable。
     */
    @GetMapping("/{id}/jobs/{jobId}")
    public BaseResponse<Map<String, Object>> job(@PathVariable long id, @PathVariable long jobId, HttpServletRequest request) {
        return ResultUtils.success(service.jobView(user(request), id, jobId));
    }

    /** POST /{id}/jobs/{jobId}/retry：Header Idempotency-Key=新UUID，JSON body={"confirmUnknownCost":true}。
     * 仅FAILED/UNKNOWN且retryable=true可用。UNKNOWN必须明确确认true，普通FAILED可传false或无body。
     * SAVED输出仅恢复提交，不付费；其他状态重试可能再次计费。默认总尝试5次，ai.interview.max-attempts可配置。
     * 网络重发保留key；下一轮主动重试使用新key；attemptCount永不清零，预算不绕过。HTTP 202后继续轮询。
     */
    @PostMapping("/{id}/jobs/{jobId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public BaseResponse<Map<String, Object>> retry(@PathVariable long id, @PathVariable long jobId, @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody(required = false) InterviewRequests.Retry body, HttpServletRequest request) {
        return ResultUtils.success(service.retry(user(request), id, jobId, key, body != null && body.isConfirmUnknownCost()));
    }

    /** GET /{id}/report：无body。返回{reportStatus,report}；未就绪report=null。
     * READY时report包含summary、scoreDetails、strengths、weaknesses、evidence、improvementPlan等。
     * 少于3道有效回答也会生成说明，但overallScore=null；调用GET不会触发生成。
     */
    @GetMapping("/{id}/report")
    public BaseResponse<Map<String, Object>> report(@PathVariable long id, HttpServletRequest request) {
        return ResultUtils.success(service.report(user(request), id));
    }

    /** DELETE /{id}：无需body，仅允许已结束房间；逻辑删除并取消未完成作业，不代表审计物理清除。 */
    @DeleteMapping("/{id}")
    public BaseResponse<Boolean> delete(@PathVariable long id, HttpServletRequest request) {
        return ResultUtils.success(service.delete(user(request), id));
    }
}
