package com.wxwagent.agent;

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
}
