package com.ljx.mianshiya.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "ai.interview")
public class InterviewConfig {
    private boolean enabled = false;
    private boolean workerEnabled = false;
    private int idleTimeoutSeconds = 300;
    private int activityTimeoutSeconds = 900;
    private int durationSeconds = 5400;
    private int leaseSeconds = 180;
    /** 单作业总尝试次数（首次+人工重试），仍受日预算/房间预算限制。 */
    private int maxAttempts = 5;
    public int attemptLimit(int persistedLimit) { return Math.max(persistedLimit, Math.max(1, Math.min(20, maxAttempts))); }
    private boolean paidCallsEnabled = false;
    private java.math.BigDecimal reservationPerCall = new java.math.BigDecimal("1");
    private java.math.BigDecimal userDailyBudget = new java.math.BigDecimal("10");
    private java.math.BigDecimal sessionBudget = new java.math.BigDecimal("10");
    public boolean paidCallsEnabled() { return paidCallsEnabled; }
}
