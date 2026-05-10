package top.wxw.wxwagent.agent.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import top.wxw.wxwagent.chat.ChatMessage;
import top.wxw.wxwagent.config.Protocol;
import top.wxw.wxwagent.mcp.McpTool;

import java.util.List;
import java.util.Map;

/**
 * LLM 提供者，封装协议特定的差异（消息格式、SSE 解析、工具定义、认证等）。
 * 每个实现（OpenAI / Anthropic）处理一种协议的全部特性。
 */
public interface LlmProvider {

    Protocol protocol();

    // ── HTTP 认证 ─────────────────────────────────────────────────────────

    String authHeaderName();
    String authHeaderValue(String apiKey);
    Map<String, String> extraHeaders();

    // ── 消息构建 ──────────────────────────────────────────────────────────

    ObjectNode convertMessage(ChatMessage msg, ObjectMapper mapper);
    ObjectNode convertUserInput(String input, List<String> imagePaths, ObjectMapper mapper);
    String extractSystemPrompt(List<ChatMessage> history);
    void customizeRequestBody(ObjectNode body);

    // ── 工具定义 ──────────────────────────────────────────────────────────

    ArrayNode buildToolsArray(List<McpTool> tools, ObjectMapper mapper);

    // ── SSE 流式解析 ─────────────────────────────────────────────────────

    String extractContentChunk(String data, ObjectMapper mapper);
    String extractReasoningChunk(String data, ObjectMapper mapper);
    boolean isStreamStop(String data);

    // ── 非流式响应解析 ───────────────────────────────────────────────────

    String extractContent(String responseBody, ObjectMapper mapper);
    String extractReasoning(String responseBody, ObjectMapper mapper);
    boolean hasToolCalls(String responseBody, ObjectMapper mapper);

    // ── 工具调用消息组装 ─────────────────────────────────────────────────

    /** 从响应中提取并添加 assistant 工具调用消息，返回需要执行的工具列表。 */
    List<ToolCallInfo> addAssistantToolMessage(ArrayNode messages, String responseBody, ObjectMapper mapper);

    /** 添加工具执行结果消息到消息数组。 */
    void addToolResults(ArrayNode messages, List<ToolCallResult> results, ObjectMapper mapper);

    // ── 标题生成 ──────────────────────────────────────────────────────────

    ObjectNode buildTitleRequestBody(String prompt, String model, ObjectMapper mapper);
    String extractTitle(String responseBody, ObjectMapper mapper);

    // ── 内部类型 ──────────────────────────────────────────────────────────

    record ToolCallInfo(String id, String name, Map<String, Object> args) {}

    record ToolCallResult(String toolCallId, String toolName, String result) {}
}
