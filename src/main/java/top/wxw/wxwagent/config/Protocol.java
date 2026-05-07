package top.wxw.wxwagent.config;

/**
 * LLM 提供商协议枚举，当前支持 OpenAI 和 Anthropic 两种协议。
 */
public enum Protocol {
    OPENAI,
    ANTHROPIC;

    /**
     * 将字符串解析为 Protocol 枚举值。
     *
     * @param s 协议名称字符串
     * @return 对应的 Protocol，无法识别时默认返回 OPENAI
     */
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
