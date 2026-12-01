package com.ljx.mianshiya.ai.core;

import lombok.Getter;

@Getter
public class AiCallException extends RuntimeException {
    private final String code;
    private final boolean retryable;
    private final Integer retryAfterSeconds;

    public AiCallException(String code, boolean retryable, Integer retryAfterSeconds) {
        super(code);
        this.code = code;
        this.retryable = retryable;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
