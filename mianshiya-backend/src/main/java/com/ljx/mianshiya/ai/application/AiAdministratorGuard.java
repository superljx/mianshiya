package com.ljx.mianshiya.ai.application;

import cn.dev33.satoken.stp.StpUtil;
import com.ljx.mianshiya.common.ErrorCode;
import com.ljx.mianshiya.exception.BusinessException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 与Sa-Token注解互补，每次AI管理调用检查数据库角色，避免撤权后的角色缓存继续生效。 */
@Aspect
@Component
@Order(0)
public class AiAdministratorGuard {
    private final JdbcTemplate jdbc;
    public AiAdministratorGuard(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Around("execution(public * com.ljx.mianshiya.controller.AiGenerationController.*(..))")
    public Object check(ProceedingJoinPoint invocation) throws Throwable {
        Object login = StpUtil.getLoginIdDefaultNull();
        if(login==null) throw new BusinessException(ErrorCode.NOT_LOGIN_ERROR);
        long id;
        try { id=Long.parseLong(String.valueOf(login)); }
        catch(NumberFormatException exception) { throw new BusinessException(ErrorCode.NOT_LOGIN_ERROR); }
        Long count=jdbc.queryForObject("select count(*) from user where id=? and isDelete=0 and userRole='admin'",Long.class,id);
        if(count==null || count!=1) throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
        return invocation.proceed();
    }
}
