package com.ljx.mianshiya.ai.application;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotRoleException;
import com.ljx.mianshiya.common.*;
import com.ljx.mianshiya.controller.AiGenerationController;
import com.ljx.mianshiya.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 仅作用于AI入口，避免修改旧接口的异常约定或输出SDK/数据库内部消息。 */
@RestControllerAdvice(assignableTypes = AiGenerationController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AiApiExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(AiApiExceptionHandler.class);
    @ExceptionHandler(BusinessException.class)
    public BaseResponse<?> business(BusinessException exception) {
        return ResultUtils.error(exception.getCode(), exception.getMessage());
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingRequestHeaderException.class, org.springframework.web.bind.MissingServletRequestParameterException.class})
    public BaseResponse<?> malformed(Exception ignored) { return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请求参数类型或JSON格式无效"); }
    @ExceptionHandler(NotLoginException.class)
    public BaseResponse<?> login(Exception ignored) { return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR); }
    @ExceptionHandler(NotRoleException.class)
    public BaseResponse<?> role(Exception ignored) { return ResultUtils.error(ErrorCode.NO_AUTH_ERROR); }
    @ExceptionHandler(IllegalArgumentException.class)
    public BaseResponse<?> invalid(IllegalArgumentException exception) {
        return ResultUtils.error(ErrorCode.PARAMS_ERROR, safeMessage(exception));
    }
    @ExceptionHandler(IllegalStateException.class)
    public BaseResponse<?> conflict(IllegalStateException exception) {
        return ResultUtils.error(ErrorCode.OPERATION_ERROR, safeMessage(exception));
    }
    private String safeMessage(RuntimeException exception) {
        String message = exception.getMessage();
        java.util.Set<String> allowed = new java.util.HashSet<>(java.util.Arrays.asList(
                "任务不存在", "幂等键已用于不同请求", "已取消任务不可重试，请创建新任务", "管理员已失效", "题库已失效",
                "没有可重试的失败项", "执行租约已失效", "题解缺少依赖题目"));
        return allowed.contains(message) ? message : "操作状态无效，请刷新后重试";
    }
    @ExceptionHandler(Exception.class)
    public BaseResponse<?> unexpected(Exception exception) {
        LOG.error("AI_API_FAILURE category={}", exception.getClass().getSimpleName());
        return ResultUtils.error(ErrorCode.OPERATION_ERROR, "AI操作暂不可用，请稍后重试");
    }
}
