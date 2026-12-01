package com.ljx.mianshiya.ai.application;

import lombok.Data;
import java.util.List;

/** AI 管理接口请求，不接收模型、密钥或系统提示词。 */
public final class GenerationRequests {
    private GenerationRequests() { }

    @Data
    public static class Questions {
        private String description;
        private String directionCode;
        private Integer count;
        private Long questionBankId;
        private Boolean generateAnswers = false;
        private String notes;
    }

    @Data
    public static class Answers {
        private List<Long> questionIds;
        private String notes;
        private Boolean overwriteExisting = false;
    }

    @Data
    public static class Review {
        private Boolean approved;
        private Long expectedVersion;
        private String comment;
        private Boolean overwriteExisting = false;
    }
}
