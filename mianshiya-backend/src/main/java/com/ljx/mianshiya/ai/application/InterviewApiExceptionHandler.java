package com.ljx.mianshiya.ai.application;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotRoleException;
import com.ljx.mianshiya.common.*;
import com.ljx.mianshiya.controller.InterviewController;
import com.ljx.mianshiya.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Private interview inputs must never appear in exception messages or SQL stack traces. */
@RestControllerAdvice(assignableTypes = InterviewController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class InterviewApiExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(InterviewApiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public BaseResponse<?> business(BusinessException exception) {
        String message = exception.getMessage();
        // Application-generated symbolic errors only; never echo arbitrary upstream messages.
        boolean safe = message != null && message.matches("[A-Z][A-Z0-9_]{1,80}");
        if (message != null && message.startsWith("AI_UNAVAILABLE")) message = "AI_UNAVAILABLE";
        else if (!safe) message = "INTERVIEW_OPERATION_FAILED";
        return ResultUtils.error(exception.getCode(), message);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingRequestHeaderException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public BaseResponse<?> malformed(Exception ignored) {
        return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请求参数类型或JSON格式无效");
    }

    @ExceptionHandler(NotLoginException.class)
    public BaseResponse<?> login(Exception ignored) { return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR); }

    @ExceptionHandler(NotRoleException.class)
    public BaseResponse<?> role(Exception ignored) { return ResultUtils.error(ErrorCode.NO_AUTH_ERROR); }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public BaseResponse<?> unexpected(Exception exception) {
        LOG.error("INTERVIEW_API_FAILURE category={}", exception.getClass().getSimpleName());
        return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "面试操作暂不可用，请保留原请求后重试");
    }
}
