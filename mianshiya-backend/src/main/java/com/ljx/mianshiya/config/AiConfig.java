package com.ljx.mianshiya.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import java.math.BigDecimal;
import java.util.*;

@Data
@Configuration
@ConfigurationProperties(prefix = "ai")
public class AiConfig {
    private boolean enabled;
    private boolean workerEnabled;
    private boolean fallbackEnabled;
    private String primaryProvider;
    private String fallbackProvider;
    private int batchSize = 5;
    private int maxCount = 50;
    private int maxAttempts = 3;
    private int workerConcurrency = 2;
    private int leaseSeconds = 180;
    private BigDecimal dailyBudget = new BigDecimal("100");
    private BigDecimal taskBudget = new BigDecimal("1");
    private Map<String, Provider> providers = new HashMap<>();

    @Data
    public static class Provider {
        private String endpoint;
        private Set<String> allowedEndpoints = new HashSet<>();
        private String apiKeyEnv;
        private String model;
        private int timeoutSeconds = 60;
        private int maxInputTokens = 12000;
        private int maxOutputTokens = 30000;
        private int concurrency = 2;
        private int rpm = 20;
        private int tpm = 100000;
        private BigDecimal inputPricePerMillion;
        private BigDecimal outputPricePerMillion;
        private String priceVersion;
    }
}
