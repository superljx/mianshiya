package com.ljx.mianshiya.ai.application;

import lombok.Data;

public final class InterviewRequests {
    private InterviewRequests() { }
    @Data public static class Create {
        private String directionCode;
        private String jobCode;
        private String experienceType;
        private Integer experienceYears;
        private String difficulty;
        private String interviewerStyle;
        private Integer maxQuestions = 10;
    }
    @Data public static class Event {
        private String clientEventId;
        private String type;
        private Long expectedVersion;
        private String content;
    }
    @Data public static class Retry { private boolean confirmUnknownCost; }
}
