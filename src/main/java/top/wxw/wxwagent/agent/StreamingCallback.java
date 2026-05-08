package top.wxw.wxwagent.agent;

import java.util.Map;

/**
 * 流式响应回调接口，用于逐块接收大模型生成的文本。
 */
public interface StreamingCallback {
    /**
     * 收到新的文本片段。
     *
     * @param chunk 增量文本内容
     */
    void onChunk(String chunk);

    /**
     * 流式输出完成。
     */
    void onComplete();

    /**
     * 发生错误。
     *
     * @param error 错误描述
     */
    void onError(String error);

    /**
     * 收到推理/思考内容（如 DeepSeek/kimi 的 reasoning_content）。
     *
     * @param content 推理内容
     */
    default void onReasoningContent(String content) {
    }

    /**
     * 工具调用结果回调。
     *
     * @param toolName 工具名称
     * @param args     参数 JSON 字符串
     * @param result   调用结果文本
     * @param isError  是否出错
     */
    default void onToolCall(String toolName, String args, String result, boolean isError) {
    }

    /**
     * 工具调用需要人工审批时回调。在工具执行前调用，阻塞等待用户决策。
     *
     * @param toolName 工具名称
     * @param args     参数 Map（key-value）
     * @return true 表示同意执行，false 表示拒绝
     */
    default boolean onToolApprovalRequired(String toolName, Map<String, Object> args) {
        return true;
    }
}
