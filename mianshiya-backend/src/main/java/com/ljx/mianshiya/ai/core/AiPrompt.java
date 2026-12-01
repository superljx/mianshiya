package com.ljx.mianshiya.ai.core;

import lombok.Value;

@Value
public class AiPrompt {
    String system;
    String user;
    String version;
}
