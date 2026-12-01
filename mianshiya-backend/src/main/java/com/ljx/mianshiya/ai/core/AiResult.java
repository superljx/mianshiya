package com.ljx.mianshiya.ai.core;

import lombok.AllArgsConstructor;
import lombok.Data;
import java.math.BigDecimal;

@Data
@AllArgsConstructor
public class AiResult {
    private String text;
    private String finishReason;
    private Long inputTokens;
    private Long outputTokens;
    private String provider;
    private String model;
    private String requestId;
    private long latencyMs;
    private BigDecimal estimatedCost;
}
