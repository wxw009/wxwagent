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
public class AnthropicProvider implements LlmProvider {

    @Override
    public Protocol protocol() {
        return Protocol.ANTHROPIC;
    }

    // ── Auth ──────────────────────────────────────────────────────────────

    @Override
    public String authHeaderName() {
        return "x-api-key";
    }

    @Override
    public String authHeaderValue(String apiKey) {
        return apiKey;
    }

    @Override
    public Map<String, String> extraHeaders() {
        return Map.of("anthropic-version", "2023-06-01");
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
                    ObjectNode source = mapper.createObjectNode();
                    source.put("type", "base64");
                    source.put("media_type", mediaType);
                    source.put("data", base64);
                    contentArr.add(mapper.createObjectNode().put("type", "image").set("source", source));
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
                    ObjectNode source = mapper.createObjectNode();
                    source.put("type", "base64");
                    source.put("media_type", mediaType);
                    source.put("data", base64);
                    contentArr.add(mapper.createObjectNode().put("type", "image").set("source", source));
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
        for (ChatMessage msg : history) {
            if ("system".equals(msg.getRole())) {
                return msg.getContent();
            }
        }
        return null;
    }

    // ── Request body ──────────────────────────────────────────────────────

    @Override
    public void customizeRequestBody(ObjectNode body) {
        body.put("max_tokens", 4096);
    }

    // ── Tools array ───────────────────────────────────────────────────────

    @Override
    public ArrayNode buildToolsArray(List<McpTool> tools, ObjectMapper mapper) {
        ArrayNode toolsArray = mapper.createArrayNode();
        for (McpTool tool : tools) {
            ObjectNode toolNode = mapper.createObjectNode();
            toolNode.put("name", tool.getQualifiedName());
            toolNode.put("description", tool.getDescription() != null ? tool.getDescription() : "");
            toolNode.set("input_schema", mapper.valueToTree(tool.getInputSchema()));
            toolsArray.add(toolNode);
        }
        return toolsArray;
    }

    // ── SSE streaming parsing ─────────────────────────────────────────────

    @Override
    public String extractContentChunk(String data, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(data);
            if ("content_block_delta".equals(root.get("type").asText(""))) {
                JsonNode delta = root.get("delta");
                if (delta != null && delta.has("text")) {
                    String text = delta.get("text").asText("");
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("解析 Anthropic SSE chunk 失败: {}", data, e);
        }
        return null;
    }

    @Override
    public String extractReasoningChunk(String data, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(data);
            String type = root.get("type").asText("");
            if ("content_block_start".equals(type)) {
                JsonNode block = root.get("content_block");
                if (block != null && block.has("thinking")) {
                    return block.get("thinking").asText("");
                }
            }
            if ("content_block_delta".equals(type)) {
                JsonNode delta = root.get("delta");
                if (delta != null) {
                    String deltaType = delta.get("type").asText("");
                    if ("thinking_delta".equals(deltaType) && delta.has("thinking")) {
                        return delta.get("thinking").asText("");
                    }
                }
            }
            if (root.has("reasoning_content")) {
                return root.get("reasoning_content").asText("");
            }
            if (root.has("delta") && root.get("delta").has("reasoning_content")) {
                return root.get("delta").get("reasoning_content").asText("");
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    @Override
    public boolean isStreamStop(String data) {
        return data.contains("\"type\":\"message_stop\"");
    }

    // ── Non-stream response parsing ───────────────────────────────────────

    @Override
    public String extractContent(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode content = root.get("content");
            if (content != null && content.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode block : content) {
                    if ("text".equals(block.get("type").asText(""))) {
                        sb.append(block.get("text").asText(""));
                    }
                }
                return sb.toString();
            }
        } catch (Exception e) {
            log.warn("解析 Anthropic 响应失败", e);
        }
        return "";
    }

    @Override
    public String extractReasoning(String responseBody, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            if (root.has("reasoning_content")) {
                return root.get("reasoning_content").asText("");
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
            return "tool_use".equals(root.get("stop_reason").asText(""));
        } catch (Exception e) {
            return false;
        }
    }

    // ── Tool call message assembly ────────────────────────────────────────

    @Override
    @SuppressWarnings("unchecked")
    public List<ToolCallInfo> addAssistantToolMessage(ArrayNode messages, String responseBody, ObjectMapper mapper) {
        List<ToolCallInfo> result = new ArrayList<>();
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode content = root.get("content");

            ObjectNode assistantMsg = mapper.createObjectNode();
            assistantMsg.put("role", "assistant");
            assistantMsg.set("content", content);
            if (root.has("reasoning_content") && !root.get("reasoning_content").isNull()) {
                assistantMsg.put("reasoning_content", root.get("reasoning_content").asText(""));
            }
            messages.add(assistantMsg);

            for (JsonNode block : content) {
                if (!"tool_use".equals(block.get("type").asText(""))) {
                    continue;
                }
                String id = block.get("id").asText("");
                String name = block.get("name").asText("");
                Map<String, Object> args = mapper.convertValue(block.get("input"), Map.class);
                result.add(new ToolCallInfo(id, name, args));
            }
        } catch (Exception e) {
            log.warn("解析 Anthropic 工具调用失败", e);
        }
        return result;
    }

    @Override
    public void addToolResults(ArrayNode messages, List<ToolCallResult> results, ObjectMapper mapper) {
        ArrayNode resultBlocks = mapper.createArrayNode();
        for (ToolCallResult r : results) {
            resultBlocks.add(mapper.createObjectNode()
                    .put("type", "tool_result")
                    .put("tool_use_id", r.toolCallId())
                    .put("content", r.result()));
        }
        ObjectNode userMsg = mapper.createObjectNode();
        userMsg.put("role", "user");
        userMsg.set("content", resultBlocks);
        messages.add(userMsg);
    }

    // ── Title generation ──────────────────────────────────────────────────

    @Override
    public ObjectNode buildTitleRequestBody(String prompt, String model, ObjectMapper mapper) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("max_tokens", 20);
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
            JsonNode content = root.get("content");
            if (content != null && content.isArray() && !content.isEmpty()) {
                return content.get(0).get("text").asText("").trim();
            }
        } catch (Exception e) {
            log.warn("解析标题响应失败", e);
        }
        return null;
    }
}
