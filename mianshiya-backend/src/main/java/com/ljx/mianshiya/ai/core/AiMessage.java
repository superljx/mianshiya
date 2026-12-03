package com.ljx.mianshiya.ai.core;

import lombok.Value;

@Value
public class AiMessage {
    String role;
    String content;
    public static AiMessage system(String text) { return new AiMessage("system", text); }
    public static AiMessage user(String text) { return new AiMessage("user", text); }
    public static AiMessage assistant(String text) { return new AiMessage("assistant", text); }
}
