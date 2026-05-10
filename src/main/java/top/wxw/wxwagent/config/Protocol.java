package top.wxw.wxwagent.config;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * LLM 提供商协议枚举，当前支持 OpenAI 和 Anthropic 两种协议。
 */
public enum Protocol {
    OPENAI,
    ANTHROPIC;

    @JsonValue
    public String getValue() {
        return name().toLowerCase();
    }

    /**
     * 将字符串解析为 Protocol 枚举值。
     */
    @JsonCreator
    public static Protocol fromString(String s) {
        if (s == null) {
            return OPENAI;
        }
        return switch (s.toLowerCase()) {
            case "anthropic" -> ANTHROPIC;
            default -> OPENAI;
        };
    }
}
