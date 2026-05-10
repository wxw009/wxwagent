package top.wxw.wxwagent.agent.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.agent.ImageUtils;
import top.wxw.wxwagent.chat.ChatMessage;
import top.wxw.wxwagent.config.Protocol;
import top.wxw.wxwagent.mcp.McpTool;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
public class OpenAiProvider implements LlmProvider {

    @Override
    public Protocol protocol() {
        return Protocol.OPENAI;
    }

    // ── Auth ──────────────────────────────────────────────────────────────

    @Override
    public String authHeaderName() {
        return "Authorization";
    }

    @Override
    public String authHeaderValue(String apiKey) {
        return "Bearer " + apiKey;
    }

    @Override
    public Map<String, String> extraHeaders() {
        return Map.of();
    }

    // ── Message building ──────────────────────────────────────────────────

    @Override
    public ObjectNode convertMessage(ChatMessage msg, ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode().put("role", msg.getRole());
        if (msg.getImagePaths() == null || msg.getImagePaths().isEmpty()) {
            node.put("content", msg.getContent());
        } else {
            ArrayNode contentArr = mapper.createArrayNode();
            if (msg.getContent() != null && !msg.getContent().isEmpty()) {
                contentArr.add(mapper.createObjectNode().put("type", "text").put("text", msg.getContent()));
            }
            for (String imgPath : msg.getImagePaths()) {
                try {
                    Path path = Paths.get(imgPath);
                    String base64 = ImageUtils.imageToBase64(path);
                    String mediaType = ImageUtils.detectMediaType(path);
                    contentArr.add(mapper.createObjectNode()
                            .put("type", "image_url")
                            .set("image_url", mapper.createObjectNode()
                                    .put("url", "data:" + mediaType + ";base64," + base64)));
                } catch (Exception e) {
                    log.warn("读取图片失败: {}", imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        if ("assistant".equals(msg.getRole()) && msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            node.put("reasoning_content", msg.getReasoningContent());
        }
        return node;
    }

    @Override
    public ObjectNode convertUserInput(String input, List<String> imagePaths, ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode().put("role", "user");
        if (imagePaths == null || imagePaths.isEmpty()) {
            node.put("content", input);
        } else {
            ArrayNode contentArr = mapper.createArrayNode();
            if (input != null && !input.isEmpty()) {
                contentArr.add(mapper.createObjectNode().put("type", "text").put("text", input));
            }
            for (String imgPath : imagePaths) {
                try {
                    Path path = Paths.get(imgPath);
                    String base64 = ImageUtils.imageToBase64(path);
                    String mediaType = ImageUtils.detectMediaType(path);
                    contentArr.add(mapper.createObjectNode()
                            .put("type", "image_url")
                            .set("image_url", mapper.createObjectNode()
                                    .put("url", "data:" + mediaType + ";base64," + base64)));
                } catch (Exception e) {
                    log.warn("读取图片失败: {}", imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        return node;
    }

    @Override
    public String extractSystemPrompt(List<ChatMessage> history) {
        return null; // OpenAI uses "system" role in messages
    }

    // ── Request body ──────────────────────────────────────────────────────

    @Override
    public void customizeRequestBody(ObjectNode body) {
        // OpenAI has no extra fields beyond model/stream/messages
    }

    // ── Tools array ───────────────────────────────────────────────────────

    @Override
    public ArrayNode buildToolsArray(List<McpTool> tools, ObjectMapper mapper) {
        ArrayNode toolsArray = mapper.createArrayNode();
        for (McpTool tool : tools) {
            ObjectNode function = mapper.createObjectNode();
            function.put("name", tool.getQualifiedName());
            function.put("description", tool.getDescription() != null ? tool.getDescription() : "");
            function.set("parameters", mapper.valueToTree(tool.getInputSchema()));
            ObjectNode toolNode = mapper.createObjectNode();
            toolNode.put("type", "function");
            toolNode.set("function", function);
            toolsArray.add(toolNode);
        }
        return toolsArray;
    }

    // ── SSE streaming parsing ─────────────────────────────────────────────

    @Override
    public String extractContentChunk(String data, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(data);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                JsonNode delta = choices.get(0).get("delta");
                if (delta != null && delta.has("content")) {
                    String content = delta.get("content").asText("");
                    if (!content.isEmpty()) {
                        return content;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("解析 OpenAI SSE chunk 失败: {}", data, e);
        }
        return null;
    }

    @Override
    public String extractReasoningChunk(String data, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(data);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                JsonNode delta = choices.get(0).get("delta");
                if (delta != null && delta.has("reasoning_content")) {
                    String reasoning = delta.get("reasoning_content").asText("");
                    if (!reasoning.isEmpty()) {
                        return reasoning;
                    }
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    @Override
    public boolean isStreamStop(String data) {
        return "[DONE]".equals(data);
    }

    // ── Non-stream response parsing ───────────────────────────────────────

    @Override
    public String extractContent(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                JsonNode message = choices.get(0).get("message");
                if (message != null && message.has("content") && !message.get("content").isNull()) {
                    return message.get("content").asText("");
                }
            }
        } catch (Exception e) {
            log.warn("解析 OpenAI 响应失败", e);
        }
        return "";
    }

    @Override
    public String extractReasoning(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                JsonNode message = choices.get(0).get("message");
                if (message != null && message.has("reasoning_content")) {
                    return message.get("reasoning_content").asText("");
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return "";
    }

    @Override
    public boolean hasToolCalls(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                return "tool_calls".equals(choices.get(0).get("finish_reason").asText(""));
            }
        } catch (Exception e) {
            // ignore
        }
        return false;
    }

    // ── Tool call message assembly ────────────────────────────────────────

    @Override
    @SuppressWarnings("unchecked")
    public List<ToolCallInfo> addAssistantToolMessage(ArrayNode messages, String responseBody, ObjectMapper mapper) {
        List<ToolCallInfo> result = new ArrayList<>();
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choice = root.get("choices").get(0);
            JsonNode message = choice.get("message");

            ObjectNode assistantMsg = mapper.createObjectNode();
            assistantMsg.put("role", "assistant");
            if (message.has("content") && !message.get("content").isNull()) {
                assistantMsg.put("content", message.get("content").asText(""));
            } else {
                assistantMsg.put("content", "");
            }
            if (message.has("reasoning_content") && !message.get("reasoning_content").isNull()) {
                assistantMsg.put("reasoning_content", message.get("reasoning_content").asText(""));
            }
            assistantMsg.set("tool_calls", message.get("tool_calls"));
            messages.add(assistantMsg);

            JsonNode toolCalls = message.get("tool_calls");
            for (JsonNode tc : toolCalls) {
                if (!"function".equals(tc.get("type").asText(""))) {
                    continue;
                }
                String id = tc.get("id").asText("");
                String name = tc.get("function").get("name").asText("");
                Map<String, Object> args = mapper.readValue(tc.get("function").get("arguments").asText("{}"), Map.class);
                result.add(new ToolCallInfo(id, name, args));
            }
        } catch (Exception e) {
            log.warn("解析 OpenAI 工具调用失败", e);
        }
        return result;
    }

    @Override
    public void addToolResults(ArrayNode messages, List<ToolCallResult> results, ObjectMapper mapper) {
        for (ToolCallResult r : results) {
            ObjectNode toolMsg = mapper.createObjectNode();
            toolMsg.put("role", "tool");
            toolMsg.put("tool_call_id", r.toolCallId());
            toolMsg.put("content", r.result());
            messages.add(toolMsg);
        }
    }

    // ── Title generation ──────────────────────────────────────────────────

    @Override
    public ObjectNode buildTitleRequestBody(String prompt, String model, ObjectMapper mapper) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("stream", false);
        ArrayNode messages = mapper.createArrayNode();
        messages.add(mapper.createObjectNode().put("role", "user").put("content", prompt));
        body.set("messages", messages);
        return body;
    }

    @Override
    public String extractTitle(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choices = root.get("choices");
            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                JsonNode message = choices.get(0).get("message");
                if (message != null && message.has("content")) {
                    return message.get("content").asText("").trim();
                }
            }
        } catch (Exception e) {
            log.warn("解析标题响应失败", e);
        }
        return null;
    }
}
