package top.wxw.wxwagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import top.wxw.wxwagent.chat.ChatMessage;
import top.wxw.wxwagent.config.ModelConfig;
import top.wxw.wxwagent.config.Protocol;
import top.wxw.wxwagent.mcp.McpClientManager;
import top.wxw.wxwagent.mcp.McpTool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;


import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import okhttp3.sse.EventSources;

/**
 * AI Agent 核心处理类，负责根据用户输入和所选模型配置以 SSE 流式方式调用 LLM API。
 */
@Slf4j
public class Agent {

    private final OkHttpClient okClient = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(30))
            .readTimeout(Duration.ofSeconds(120))
            .build();

    private final ObjectMapper mapper = new ObjectMapper();
    private CompletableFuture<Void> currentFuture;
    private EventSource currentEventSource;
    private McpClientManager mcpClientManager;

    public void setMcpClientManager(McpClientManager mcpClientManager) {
        this.mcpClientManager = mcpClientManager;
    }

    private List<McpTool> getMcpTools() {
        if (mcpClientManager == null) {
            return List.of();
        }
        return mcpClientManager.listAllTools();
    }

    /**
     * 处理用户输入，异步调用大模型 API，一次性返回完整响应。
     *
     * @param input       用户输入文本
     * @param imagePaths  当前消息关联的图片路径列表（可为空）
     * @param history     当前会话历史消息
     * @param modelConfig 当前激活的模型配置
     * @param callback    响应回调
     */
    public void process(String input, List<String> imagePaths, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        if (modelConfig == null) {
            callback.onError("错误: 未选择模型配置，请先在菜单【模型】中选择一个配置，或在【配置】中添加模型。");
            return;
        }
        if (!modelConfig.isValid()) {
            callback.onError("错误: 当前模型配置不完整，请检查模型名称、API Key 和 Base URL 是否已填写。");
            return;
        }

        List<McpTool> tools = getMcpTools();
        boolean hasTools = !tools.isEmpty();

        switch (modelConfig.getProtocol()) {
            case OPENAI -> {
                if (hasTools) {
                    currentFuture = requestOpenAIWithTools(input, imagePaths, history, modelConfig, tools, callback);
                } else {
                    currentFuture = requestOpenAI(input, imagePaths, history, modelConfig, callback);
                }
            }
            case ANTHROPIC -> {
                if (hasTools) {
                    currentFuture = requestAnthropicWithTools(input, imagePaths, history, modelConfig, tools, callback);
                } else {
                    currentFuture = requestAnthropic(input, imagePaths, history, modelConfig, callback);
                }
            }
        }
    }

    /** 取消当前正在进行的请求。 */
    public void cancel() {
        if (currentEventSource != null) {
            currentEventSource.cancel();
            currentEventSource = null;
        }
        if (currentFuture != null) {
            currentFuture.cancel(true);
            currentFuture = null;
        }
    }

    /** 用 OkHttp 异步执行请求，返回 CompletableFuture。 */
    private CompletableFuture<Response> executeAsync(Request request) {
        CompletableFuture<Response> future = new CompletableFuture<>();
        okClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                future.completeExceptionally(e);
            }
            @Override
            public void onResponse(Call call, Response response) {
                future.complete(response);
            }
        });
        return future;
    }

    private CompletableFuture<Void> requestOpenAI(String input, List<String> imagePaths, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            for (ChatMessage msg : history) {
                messages.add(buildOpenAiMessageNode(msg));
            }
            messages.add(buildOpenAiUserNode(input, imagePaths));

            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("stream", modelConfig.isStream());
            body.set("messages", messages);

            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.OPENAI);

            Request okReq = new Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer " + modelConfig.getApiKey())
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(body.toString(),
                            MediaType.get("application/json; charset=utf-8")))
                    .build();

            log.info("调用 OpenAI API: " + endpoint + ", model=" + modelConfig.getModel() + ", stream=" + modelConfig.isStream());
            log.info("OpenAI 请求体: " + body.toString());

            if (modelConfig.isStream()) {
                EventSource.Factory factory = EventSources.createFactory(okClient);
                currentEventSource = factory.newEventSource(okReq, new EventSourceListener() {
                    private boolean finished;

                    @Override
                    public void onEvent(EventSource es, String id, String type, String data) {
                        if (finished) return;
                        if ("[DONE]".equals(data)) {
                            finished = true;
                            log.info("OpenAI SSE 流结束");
                            callback.onComplete();
                            return;
                        }
                        String chunk = extractOpenAiChunk(data);
                        if (chunk != null && !chunk.isEmpty()) {
                            log.debug("OpenAI SSE chunk: " + chunk);
                            callback.onChunk(chunk);
                        }
                        String reasoning = extractOpenAiReasoningChunk(data);
                        if (reasoning != null && !reasoning.isEmpty()) {
                            log.debug("OpenAI SSE reasoning: " + reasoning);
                            callback.onReasoningContent(reasoning);
                        }
                    }

                    @Override
                    public void onClosed(EventSource es) {
                        if (!finished) {
                            callback.onComplete();
                        }
                    }

                    @Override
                    public void onFailure(EventSource es, Throwable t, okhttp3.Response response) {
                        if (t instanceof CancellationException) return;
                        if (response != null) {
                            try {
                                String errorBody = response.body() != null
                                        ? response.body().string() : "";
                                log.warn("OpenAI API 错误响应: " + response.code() + "\n" + errorBody);
                                callback.onError("API 错误 (" + response.code() + "): "
                                        + extractError(errorBody));
                            } catch (IOException ex) {
                                callback.onError("API 错误 (" + response.code() + ")");
                            }
                        } else {
                            log.error( "OpenAI API 请求异常", t);
                            callback.onError("请求异常: " + t.getMessage());
                        }
                    }
                });
                return CompletableFuture.completedFuture(null);
            } else {
                return executeAsync(okReq)
                        .thenAccept(response -> {
                            try {
                                String respBody = response.body().string();
                                if (response.code() != 200) {
                                    log.warn("OpenAI API 错误响应: " + response.code() + "\n" + respBody);
                                    callback.onError("API 错误 (" + response.code() + "): " + extractError(respBody));
                                    return;
                                }
                                log.info("OpenAI 响应: " + respBody);
                                JsonNode root = mapper.readTree(respBody);
                                JsonNode choices = root.get("choices");
                                if (choices != null && choices.isArray() && !choices.isEmpty()) {
                                    JsonNode message = choices.get(0).get("message");
                                    if (message != null && message.has("content")) {
                                        String content = message.get("content").asText("");
                                        if (!content.isEmpty()) {
                                            callback.onChunk(content);
                                        }
                                    }
                                    if (message != null && message.has("reasoning_content")) {
                                        String reasoning = message.get("reasoning_content").asText("");
                                        if (!reasoning.isEmpty()) {
                                            callback.onReasoningContent(reasoning);
                                        }
                                    }
                                }
                                callback.onComplete();
                            } catch (IOException e) {
                                callback.onError("读取响应失败: " + e.getMessage());
                            } catch (Exception e) {
                                log.warn( "解析 OpenAI 响应失败", e);
                                callback.onError("解析响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.error( "OpenAI API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            }
        } catch (Exception e) {
            log.error( "构造 OpenAI 请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private ObjectNode buildOpenAiMessageNode(ChatMessage msg) {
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
                    String base64 = imageToBase64(path);
                    String mediaType = detectMediaType(path);
                    contentArr.add(mapper.createObjectNode()
                            .put("type", "image_url")
                            .set("image_url", mapper.createObjectNode().put("url", "data:" + mediaType + ";base64," + base64)));
                } catch (Exception e) {
                    log.warn( "读取图片失败: " + imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        if ("assistant".equals(msg.getRole()) && msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            node.put("reasoning_content", msg.getReasoningContent());
        }
        return node;
    }

    private ObjectNode buildOpenAiUserNode(String input, List<String> imagePaths) {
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
                    String base64 = imageToBase64(path);
                    String mediaType = detectMediaType(path);
                    contentArr.add(mapper.createObjectNode()
                            .put("type", "image_url")
                            .set("image_url", mapper.createObjectNode().put("url", "data:" + mediaType + ";base64," + base64)));
                } catch (Exception e) {
                    log.warn( "读取图片失败: " + imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        return node;
    }

    private CompletableFuture<Void> requestAnthropic(String input, List<String> imagePaths, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            String systemPrompt = null;
            for (ChatMessage msg : history) {
                if ("system".equals(msg.getRole())) {
                    systemPrompt = msg.getContent();
                    continue;
                }
                messages.add(buildAnthropicMessageNode(msg));
            }
            messages.add(buildAnthropicUserNode(input, imagePaths));

            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("max_tokens", 4096);
            body.put("stream", modelConfig.isStream());
            if (systemPrompt != null) {
                body.put("system", systemPrompt);
            }
            body.set("messages", messages);

            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.ANTHROPIC);

            Request okReq = new Request.Builder()
                    .url(endpoint)
                    .header("x-api-key", modelConfig.getApiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(body.toString(),
                            MediaType.get("application/json; charset=utf-8")))
                    .build();

            log.info("调用 Anthropic API: " + endpoint + ", model=" + modelConfig.getModel() + ", stream=" + modelConfig.isStream());
            log.info("Anthropic 请求体: " + body.toString());

            if (modelConfig.isStream()) {
                EventSource.Factory factory = EventSources.createFactory(okClient);
                currentEventSource = factory.newEventSource(okReq, new EventSourceListener() {
                    private boolean finished;

                    @Override
                    public void onEvent(EventSource es, String id, String type, String data) {
                        if (finished) return;
                        if (data.contains("\"type\":\"message_stop\"")) {
                            finished = true;
                            log.info("Anthropic SSE 流结束");
                            callback.onComplete();
                            return;
                        }
                        String chunk = extractAnthropicChunk(data);
                        if (chunk != null && !chunk.isEmpty()) {
                            log.debug("Anthropic SSE chunk: " + chunk);
                            callback.onChunk(chunk);
                        }
                        String reasoning = extractAnthropicReasoningChunk(data);
                        if (reasoning != null && !reasoning.isEmpty()) {
                            log.debug("Anthropic SSE reasoning: " + reasoning);
                            callback.onReasoningContent(reasoning);
                        }
                    }

                    @Override
                    public void onClosed(EventSource es) {
                        if (!finished) {
                            callback.onComplete();
                        }
                    }

                    @Override
                    public void onFailure(EventSource es, Throwable t, okhttp3.Response response) {
                        if (t instanceof CancellationException) return;
                        if (response != null) {
                            try {
                                String errorBody = response.body() != null
                                        ? response.body().string() : "";
                                log.warn("Anthropic API 错误响应: " + response.code() + "\n" + errorBody);
                                callback.onError("API 错误 (" + response.code() + "): "
                                        + extractError(errorBody));
                            } catch (IOException ex) {
                                callback.onError("API 错误 (" + response.code() + ")");
                            }
                        } else {
                            log.error( "Anthropic API 请求异常", t);
                            callback.onError("请求异常: " + t.getMessage());
                        }
                    }
                });
                return CompletableFuture.completedFuture(null);
            } else {
                return executeAsync(okReq)
                        .thenAccept(response -> {
                            try {
                                String respBody = response.body().string();
                                if (response.code() != 200) {
                                    log.warn("Anthropic API 错误响应: " + response.code() + "\n" + respBody);
                                    callback.onError("API 错误 (" + response.code() + "): " + extractError(respBody));
                                    return;
                                }
                                log.info("Anthropic 响应: " + respBody);
                                JsonNode root = mapper.readTree(respBody);
                                JsonNode content = root.get("content");
                                if (content != null && content.isArray() && !content.isEmpty()) {
                                    String text = content.get(0).get("text").asText("");
                                    if (!text.isEmpty()) {
                                        callback.onChunk(text);
                                    }
                                }
                                if (root.has("reasoning_content")) {
                                    String reasoning = root.get("reasoning_content").asText("");
                                    if (!reasoning.isEmpty()) {
                                        callback.onReasoningContent(reasoning);
                                    }
                                }
                                callback.onComplete();
                            } catch (IOException e) {
                                callback.onError("读取响应失败: " + e.getMessage());
                            } catch (Exception e) {
                                log.warn( "解析 Anthropic 响应失败", e);
                                callback.onError("解析响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.error( "Anthropic API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            }
        } catch (Exception e) {
            log.error( "构造 Anthropic 请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private ObjectNode buildAnthropicMessageNode(ChatMessage msg) {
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
                    String base64 = imageToBase64(path);
                    String mediaType = detectMediaType(path);
                    ObjectNode source = mapper.createObjectNode();
                    source.put("type", "base64");
                    source.put("media_type", mediaType);
                    source.put("data", base64);
                    contentArr.add(mapper.createObjectNode().put("type", "image").set("source", source));
                } catch (Exception e) {
                    log.warn( "读取图片失败: " + imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        if ("assistant".equals(msg.getRole()) && msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            node.put("reasoning_content", msg.getReasoningContent());
        }
        return node;
    }

    private ObjectNode buildAnthropicUserNode(String input, List<String> imagePaths) {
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
                    String base64 = imageToBase64(path);
                    String mediaType = detectMediaType(path);
                    ObjectNode source = mapper.createObjectNode();
                    source.put("type", "base64");
                    source.put("media_type", mediaType);
                    source.put("data", base64);
                    contentArr.add(mapper.createObjectNode().put("type", "image").set("source", source));
                } catch (Exception e) {
                    log.warn( "读取图片失败: " + imgPath, e);
                }
            }
            node.set("content", contentArr);
        }
        return node;
    }

    private String imageToBase64(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private String detectMediaType(Path path) {
        String name = path.getFileName().toString().toLowerCase();
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    /**
     * 根据 baseUrl 和协议拼接完整端点地址。
     * 如果 baseUrl 尚未包含 /v1/ 前缀，会自动补上。
     */
    private String buildEndpoint(String baseUrl, Protocol protocol) {
        String endpoint = baseUrl.trim();
        if (!endpoint.endsWith("/")) {
            endpoint += "/";
        }
        if (!endpoint.contains("/v1/") && !endpoint.endsWith("/v1")) {
            endpoint += "v1/";
        }
        endpoint += (protocol == Protocol.OPENAI) ? "chat/completions" : "messages";
        return endpoint;
    }

    private String extractOpenAiChunk(String data) {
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
            log.debug( "解析 OpenAI SSE chunk 失败: " + data, e);
        }
        return null;
    }

    private String extractOpenAiReasoningChunk(String data) {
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
            // ignore parsing failures for reasoning
        }
        return null;
    }

    private String extractAnthropicChunk(String data) {
        try {
            JsonNode root = mapper.readTree(data);
            String type = root.get("type").asText("");
            if ("content_block_delta".equals(type)) {
                JsonNode delta = root.get("delta");
                if (delta != null && delta.has("text")) {
                    String text = delta.get("text").asText("");
                    if (!text.isEmpty()) {
                        return text;
                    }
                }
            }
        } catch (Exception e) {
            log.debug( "解析 Anthropic SSE chunk 失败: " + data, e);
        }
        return null;
    }

    private String extractAnthropicReasoningChunk(String data) {
        try {
            JsonNode root = mapper.readTree(data);
            String type = root.get("type").asText("");
            // Anthropic thinking/redacted_thinking 格式
            if ("content_block_start".equals(type)) {
                JsonNode contentBlock = root.get("content_block");
                if (contentBlock != null && contentBlock.has("thinking")) {
                    return contentBlock.get("thinking").asText("");
                }
            }
            if ("content_block_delta".equals(type)) {
                JsonNode delta = root.get("delta");
                if (delta != null) {
                    String deltaType = delta.get("type").asText("");
                    if ("thinking_delta".equals(deltaType) && delta.has("thinking")) {
                        return delta.get("thinking").asText("");
                    }
                    if ("signature_delta".equals(deltaType) && delta.has("signature")) {
                        return null; // signature is not reasoning content
                    }
                }
            }
            // 通用格式：顶层或 delta 中有 reasoning_content
            if (root.has("reasoning_content")) {
                return root.get("reasoning_content").asText("");
            }
            // 兼容部分 API 把 reasoning_content 放在 delta 中
            if (root.has("delta") && root.get("delta").has("reasoning_content")) {
                return root.get("delta").get("reasoning_content").asText("");
            }
        } catch (Exception e) {
            // ignore parsing failures for reasoning
        }
        return null;
    }

    private static boolean isErrorResult(String result) {
        return result != null && (result.startsWith("错误:") || result.startsWith("调用工具失败:"));
    }

    private String extractError(String json) {
        try {
            JsonNode root = mapper.readTree(json);
            JsonNode error = root.get("error");
            if (error != null) {
                return error.get("message").asText(json);
            }
            return json;
        } catch (Exception e) {
            return json;
        }
    }

    /**
     * 根据用户输入和 Agent 回复生成会话标题。
     */
    public void generateTitle(String userInput, String agentReply, ModelConfig modelConfig, Consumer<String> callback) {
        if (modelConfig == null || !modelConfig.isValid()) {
            callback.accept(null);
            return;
        }
        String prompt = "请根据以下对话内容，给这个聊天会话起一个简短的中文标题（不超过10个字），只返回标题本身，不要加任何引号或解释：\n\n用户："
                + userInput + "\n助手：" + agentReply;
        CompletableFuture<String> future;
        if (modelConfig.getProtocol() == Protocol.OPENAI) {
            future = requestTitleOpenAI(prompt, modelConfig);
        } else {
            future = requestTitleAnthropic(prompt, modelConfig);
        }
        future.thenAccept(callback)
                .exceptionally(e -> {
                    log.warn( "生成标题失败", e);
                    callback.accept(null);
                    return null;
                });
    }

    private CompletableFuture<String> requestTitleOpenAI(String prompt, ModelConfig modelConfig) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            messages.add(mapper.createObjectNode().put("role", "user").put("content", prompt));
            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("stream", false);
            body.set("messages", messages);
            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.OPENAI);
            Request okReq = new Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer " + modelConfig.getApiKey())
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(body.toString(),
                            MediaType.get("application/json; charset=utf-8")))
                    .build();
            return executeAsync(okReq)
                    .thenApply(response -> {
                        try {
                            String respBody = response.body().string();
                            if (response.code() != 200) {
                                log.warn("生成标题 API 错误: " + response.code() + " " + respBody);
                                return null;
                            }
                            JsonNode root = mapper.readTree(respBody);
                            JsonNode choices = root.get("choices");
                            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                                JsonNode message = choices.get(0).get("message");
                                if (message != null && message.has("content")) {
                                    return message.get("content").asText("").trim();
                                }
                            }
                        } catch (IOException e) {
                            log.warn("读取标题响应失败", e);
                        } catch (Exception e) {
                            log.warn( "解析标题响应失败", e);
                        }
                        return null;
                    });
        } catch (Exception e) {
            log.error( "构造标题请求失败", e);
            return CompletableFuture.completedFuture(null);
        }
    }

    private CompletableFuture<String> requestTitleAnthropic(String prompt, ModelConfig modelConfig) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            messages.add(mapper.createObjectNode().put("role", "user").put("content", prompt));
            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("max_tokens", 20);
            body.put("stream", false);
            body.set("messages", messages);
            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.ANTHROPIC);
            Request okReq = new Request.Builder()
                    .url(endpoint)
                    .header("x-api-key", modelConfig.getApiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(body.toString(),
                            MediaType.get("application/json; charset=utf-8")))
                    .build();
            return executeAsync(okReq)
                    .thenApply(response -> {
                        try {
                            String respBody = response.body().string();
                            if (response.code() != 200) {
                                log.warn("生成标题 API 错误: " + response.code() + " " + respBody);
                                return null;
                            }
                            JsonNode root = mapper.readTree(respBody);
                            JsonNode content = root.get("content");
                            if (content != null && content.isArray() && !content.isEmpty()) {
                                return content.get(0).get("text").asText("").trim();
                            }
                        } catch (IOException e) {
                            log.warn("读取标题响应失败", e);
                        } catch (Exception e) {
                            log.warn( "解析标题响应失败", e);
                        }
                        return null;
                    });
        } catch (Exception e) {
            log.error( "构造标题请求失败", e);
            return CompletableFuture.completedFuture(null);
        }
    }

    // ---------- MCP Function Calling (OpenAI) ----------

    private CompletableFuture<Void> requestOpenAIWithTools(String input, List<String> imagePaths, List<ChatMessage> history, ModelConfig modelConfig, List<McpTool> tools, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            for (ChatMessage msg : history) {
                messages.add(buildOpenAiMessageNode(msg));
            }
            messages.add(buildOpenAiUserNode(input, imagePaths));

            ArrayNode toolsArray = buildOpenAiToolsArray(tools);
            return toolLoopOpenAI(messages, toolsArray, modelConfig, callback, 0);
        } catch (Exception e) {
            log.error( "构造 OpenAI 工具请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private ArrayNode buildOpenAiToolsArray(List<McpTool> tools) {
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

    private CompletableFuture<Void> toolLoopOpenAI(ArrayNode messages, ArrayNode toolsArray, ModelConfig modelConfig, StreamingCallback callback, int depth) {
        if (depth > 22) {
            callback.onError("工具调用次数超过上限(22次)");
            return CompletableFuture.completedFuture(null);
        }

        // 深度0 且启用流式时，走 SSE 流式路径
        if (depth == 0 && modelConfig.isStream()) {
            return toolLoopOpenAIStreaming(messages, toolsArray, modelConfig, callback);
        }

        ObjectNode body = mapper.createObjectNode();
        body.put("model", modelConfig.getModel());
        body.put("stream", false);
        body.set("messages", messages);
        body.set("tools", toolsArray);

        String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.OPENAI);

        log.info("OpenAI tool-loop 请求体[深度" + depth + "]: " + body.toString());

        Request okReq = new Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer " + modelConfig.getApiKey())
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toString(),
                        MediaType.get("application/json; charset=utf-8")))
                .build();

        return executeAsync(okReq)
                .thenCompose(response -> {
                    try {
                        String respBody = response.body().string();
                        if (response.code() != 200) {
                            log.warn("OpenAI tool-loop 错误响应: " + response.code() + "\n" + respBody);
                            callback.onError("API 错误 (" + response.code() + "): " + extractError(respBody));
                            return CompletableFuture.completedFuture(null);
                        }
                        log.info("OpenAI tool-loop 响应[深度" + depth + "]: " + respBody);
                        JsonNode root = mapper.readTree(respBody);
                        JsonNode choices = root.get("choices");
                        if (choices == null || !choices.isArray() || choices.isEmpty()) {
                            callback.onComplete();
                            return CompletableFuture.completedFuture(null);
                        }
                        JsonNode choice = choices.get(0);
                        String finishReason = choice.has("finish_reason") ? choice.get("finish_reason").asText("") : "";
                        JsonNode message = choice.get("message");

                        if ("tool_calls".equals(finishReason) && message != null && message.has("tool_calls")) {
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
                                String toolCallId = tc.get("id").asText("");
                                String functionName = tc.get("function").get("name").asText("");
                                String arguments = tc.get("function").get("arguments").asText("{}");

                                @SuppressWarnings("unchecked")
                                Map<String, Object> args = mapper.readValue(arguments, Map.class);

                                if (mcpClientManager.isApprovalRequired(functionName)
                                        && !callback.onToolApprovalRequired(functionName, args)) {
                                    String cancelMsg = "用户取消了操作: " + functionName + "，会话已中止。";
                                    log.info(cancelMsg);
                                    callback.onError(cancelMsg);
                                    return CompletableFuture.completedFuture(null);
                                }

                                String result = mcpClientManager.callTool(functionName, args);
                                log.info("OpenAI tool-loop 工具调用[深度" + depth + "]: " + functionName + " → " + (result != null && result.length() > 200 ? result.substring(0, 200) + "..." : result));
                                callback.onToolCall(functionName, arguments, result, isErrorResult(result));

                                ObjectNode toolMsg = mapper.createObjectNode();
                                toolMsg.put("role", "tool");
                                toolMsg.put("tool_call_id", toolCallId);
                                toolMsg.put("content", result);
                                messages.add(toolMsg);
                            }
                            return toolLoopOpenAI(messages, toolsArray, modelConfig, callback, depth + 1);
                        }

                        if (message != null && message.has("content") && !message.get("content").isNull()) {
                            String content = message.get("content").asText("");
                            if (!content.isEmpty()) {
                                callback.onChunk(content);
                            }
                        }
                        if (message != null && message.has("reasoning_content")) {
                            String reasoning = message.get("reasoning_content").asText("");
                            if (!reasoning.isEmpty()) {
                                callback.onReasoningContent(reasoning);
                            }
                        }
                        callback.onComplete();
                        return CompletableFuture.completedFuture(null);
                    } catch (IOException e) {
                        callback.onError("读取响应失败: " + e.getMessage());
                        return CompletableFuture.completedFuture(null);
                    } catch (Exception e) {
                        log.warn( "解析 OpenAI 响应失败", e);
                        callback.onError("解析响应失败: " + e.getMessage());
                        return CompletableFuture.completedFuture(null);
                    }
                })
                .exceptionally(e -> {
                    if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                        return null;
                    }
                    log.error( "OpenAI API 请求异常", e);
                    callback.onError("请求异常: " + e.getCause().getMessage());
                    return null;
                });
    }

    // ---------- MCP Function Calling (Anthropic) ----------

    /** 带流式输出的首轮工具调用（深度0）。流式展示内容，流结束后检测工具调用。 */
    private CompletableFuture<Void> toolLoopOpenAIStreaming(ArrayNode messages, ArrayNode toolsArray, ModelConfig modelConfig, StreamingCallback callback) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", modelConfig.getModel());
        body.put("stream", true);
        body.set("messages", messages);
        body.set("tools", toolsArray);

        String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.OPENAI);
        log.info("OpenAI tool-loop 流式请求体[深度0]: " + body.toString());

        Request okReq = new Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer " + modelConfig.getApiKey())
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toString(),
                        MediaType.get("application/json; charset=utf-8")))
                .build();

        CompletableFuture<Void> future = new CompletableFuture<>();
        EventSource.Factory factory = EventSources.createFactory(okClient);
        currentEventSource = factory.newEventSource(okReq, new EventSourceListener() {
            private boolean finished;
            private final StringBuilder contentBuf = new StringBuilder();
            private final StringBuilder reasoningBuf = new StringBuilder();
            private final Map<Integer, ToolCallAccum> toolCallMap = new LinkedHashMap<>();

            @Override
            public void onEvent(EventSource es, String id, String type, String data) {
                if (finished) return;
                if ("[DONE]".equals(data)) {
                    finished = true;
                    handleStreamEnd();
                    return;
                }
                try {
                    JsonNode root = mapper.readTree(data);
                    JsonNode choices = root.get("choices");
                    if (choices == null || !choices.isArray() || choices.isEmpty()) return;
                    JsonNode delta = choices.get(0).get("delta");
                    if (delta == null) return;

                    if (delta.has("content")) {
                        String c = delta.get("content").asText("");
                        if (!c.isEmpty()) {
                            contentBuf.append(c);
                            callback.onChunk(c);
                        }
                    }
                    if (delta.has("reasoning_content")) {
                        String r = delta.get("reasoning_content").asText("");
                        if (!r.isEmpty()) {
                            reasoningBuf.append(r);
                            callback.onReasoningContent(r);
                        }
                    }
                    if (delta.has("tool_calls")) {
                        for (JsonNode tc : delta.get("tool_calls")) {
                            int idx = tc.get("index").asInt();
                            ToolCallAccum acc = toolCallMap.computeIfAbsent(idx, k -> new ToolCallAccum());
                            if (tc.has("id") && !tc.get("id").isNull()) acc.id = tc.get("id").asText();
                            if (tc.has("type") && !tc.get("type").isNull()) acc.type = tc.get("type").asText();
                            if (tc.has("function")) {
                                JsonNode func = tc.get("function");
                                if (func.has("name") && !func.get("name").isNull()) acc.name = func.get("name").asText();
                                if (func.has("arguments") && !func.get("arguments").isNull())
                                    acc.args.append(func.get("arguments").asText());
                            }
                        }
                    }
                } catch (Exception e) {
                    log.warn("解析 SSE 流式 chunk 失败", e);
                }
            }

            private void handleStreamEnd() {
                if (!toolCallMap.isEmpty()) {
                    // 构建 assistant 消息的 tool_calls
                    ArrayNode toolCallsNode = mapper.createArrayNode();
                    for (ToolCallAccum acc : toolCallMap.values()) {
                        ObjectNode tc = mapper.createObjectNode();
                        tc.put("id", acc.id);
                        tc.put("type", acc.type);
                        ObjectNode func = mapper.createObjectNode();
                        func.put("name", acc.name);
                        func.put("arguments", acc.args.toString());
                        tc.set("function", func);
                        toolCallsNode.add(tc);
                    }

                    ObjectNode assistantMsg = mapper.createObjectNode();
                    assistantMsg.put("role", "assistant");
                    assistantMsg.put("content", contentBuf.toString());
                    if (reasoningBuf.length() > 0) {
                        assistantMsg.put("reasoning_content", reasoningBuf.toString());
                    }
                    assistantMsg.set("tool_calls", toolCallsNode);
                    messages.add(assistantMsg);

                    // 在主线程执行工具调用
                    CompletableFuture.runAsync(() -> {
                        for (ToolCallAccum acc : toolCallMap.values()) {
                            try {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> args = mapper.readValue(acc.args.toString(), Map.class);
                                if (mcpClientManager.isApprovalRequired(acc.name)
                                        && !callback.onToolApprovalRequired(acc.name, args)) {
                                    String cancelMsg = "用户取消了操作: " + acc.name + "，会话已中止。";
                                    log.info(cancelMsg);
                                    callback.onError(cancelMsg);
                                    future.complete(null);
                                    return;
                                }
                                String result = mcpClientManager.callTool(acc.name, args);
                                log.info("OpenAI tool-loop 流式工具调用: " + acc.name + " → " + (result != null && result.length() > 200 ? result.substring(0, 200) + "..." : result));
                                callback.onToolCall(acc.name, acc.args.toString(), result, isErrorResult(result));

                                ObjectNode toolMsg = mapper.createObjectNode();
                                toolMsg.put("role", "tool");
                                toolMsg.put("tool_call_id", acc.id);
                                toolMsg.put("content", result);
                                messages.add(toolMsg);
                            } catch (Exception e) {
                                log.warn("执行工具调用失败: " + acc.name, e);
                                callback.onToolCall(acc.name, acc.args.toString(), "执行失败: " + e.getMessage(), true);
                            }
                        }
                        // 继续工具循环（深度1，非流式）
                        toolLoopOpenAI(messages, toolsArray, modelConfig, callback, 1)
                                .thenRun(() -> future.complete(null))
                                .exceptionally(e -> { future.completeExceptionally(e); return null; });
                    }, Runnable::run);
                } else {
                    callback.onComplete();
                    future.complete(null);
                }
            }

            @Override
            public void onClosed(EventSource es) {
                if (!finished) {
                    finished = true;
                    handleStreamEnd();
                }
            }

            @Override
            public void onFailure(EventSource es, Throwable t, okhttp3.Response response) {
                if (t instanceof CancellationException || t instanceof InterruptedException) {
                    future.complete(null);
                    return;
                }
                if (response != null) {
                    try {
                        String errorBody = response.body() != null ? response.body().string() : "";
                        log.warn("OpenAI SSE 流式错误: " + response.code() + "\n" + errorBody);
                        callback.onError("API 错误 (" + response.code() + "): " + extractError(errorBody));
                    } catch (IOException ex) {
                        callback.onError("API 错误 (" + response.code() + ")");
                    }
                } else {
                    log.error("OpenAI SSE 流式请求异常", t);
                    callback.onError("请求异常: " + t.getMessage());
                }
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    private static class ToolCallAccum {
        String id = "";
        String type = "function";
        String name = "";
        StringBuilder args = new StringBuilder();
    }

    private CompletableFuture<Void> requestAnthropicWithTools(String input, List<String> imagePaths, List<ChatMessage> history, ModelConfig modelConfig, List<McpTool> tools, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            String systemPrompt = null;
            for (ChatMessage msg : history) {
                if ("system".equals(msg.getRole())) {
                    systemPrompt = msg.getContent();
                    continue;
                }
                messages.add(buildAnthropicMessageNode(msg));
            }
            messages.add(buildAnthropicUserNode(input, imagePaths));

            ArrayNode toolsArray = buildAnthropicToolsArray(tools);
            return toolLoopAnthropic(messages, toolsArray, systemPrompt, modelConfig, callback, 0);
        } catch (Exception e) {
            log.error( "构造 Anthropic 工具请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private ArrayNode buildAnthropicToolsArray(List<McpTool> tools) {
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

    /** 带流式输出的首轮 Anthropic 工具调用（深度0）。流式展示内容，流结束后检测 tool_use。 */
    private CompletableFuture<Void> toolLoopAnthropicStreaming(ArrayNode messages, ArrayNode toolsArray, String systemPrompt, ModelConfig modelConfig, StreamingCallback callback) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", modelConfig.getModel());
        body.put("max_tokens", 4096);
        body.put("stream", true);
        if (systemPrompt != null) {
            body.put("system", systemPrompt);
        }
        body.set("messages", messages);
        body.set("tools", toolsArray);

        String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.ANTHROPIC);
        log.info("Anthropic tool-loop 流式请求体[深度0]: " + body.toString());

        Request okReq = new Request.Builder()
                .url(endpoint)
                .header("x-api-key", modelConfig.getApiKey())
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toString(),
                        MediaType.get("application/json; charset=utf-8")))
                .build();

        CompletableFuture<Void> future = new CompletableFuture<>();
        EventSource.Factory factory = EventSources.createFactory(okClient);
        currentEventSource = factory.newEventSource(okReq, new EventSourceListener() {
            private boolean finished;
            private String stopReason;
            private final StringBuilder contentBuf = new StringBuilder();
            private final StringBuilder reasoningBuf = new StringBuilder();
            private final Map<Integer, ToolCallAccum> toolUseMap = new LinkedHashMap<>();

            @Override
            public void onEvent(EventSource es, String id, String type, String data) {
                if (finished) return;
                try {
                    JsonNode root = mapper.readTree(data);
                    String eventType = root.get("type").asText("");

                    if ("content_block_start".equals(eventType)) {
                        JsonNode block = root.get("content_block");
                        if (block != null) {
                            int idx = root.get("index").asInt(0);
                            String blockType = block.get("type").asText("");
                            if ("tool_use".equals(blockType)) {
                                ToolCallAccum acc = new ToolCallAccum();
                                acc.id = block.get("id").asText("");
                                acc.name = block.get("name").asText("");
                                toolUseMap.put(idx, acc);
                            } else if ("thinking".equals(blockType) && block.has("thinking")) {
                                String thinking = block.get("thinking").asText("");
                                if (!thinking.isEmpty()) {
                                    reasoningBuf.append(thinking);
                                    callback.onReasoningContent(thinking);
                                }
                            }
                        }
                    } else if ("content_block_delta".equals(eventType)) {
                        JsonNode delta = root.get("delta");
                        if (delta != null) {
                            String deltaType = delta.get("type").asText("");
                            if ("text_delta".equals(deltaType) && delta.has("text")) {
                                String text = delta.get("text").asText("");
                                if (!text.isEmpty()) {
                                    contentBuf.append(text);
                                    callback.onChunk(text);
                                }
                            } else if ("input_json_delta".equals(deltaType) && delta.has("partial_json")) {
                                int idx = root.get("index").asInt(0);
                                ToolCallAccum acc = toolUseMap.get(idx);
                                if (acc != null) {
                                    acc.args.append(delta.get("partial_json").asText(""));
                                }
                            } else if ("thinking_delta".equals(deltaType) && delta.has("thinking")) {
                                String thinking = delta.get("thinking").asText("");
                                if (!thinking.isEmpty()) {
                                    reasoningBuf.append(thinking);
                                    callback.onReasoningContent(thinking);
                                }
                            }
                        }
                    } else if ("message_delta".equals(eventType)) {
                        JsonNode msgDelta = root.get("delta");
                        if (msgDelta != null && msgDelta.has("stop_reason")) {
                            stopReason = msgDelta.get("stop_reason").asText("");
                        }
                    } else if ("message_stop".equals(eventType)) {
                        finished = true;
                        handleStreamEnd();
                    }
                } catch (Exception e) {
                    log.debug("解析 Anthropic SSE 事件失败", e);
                }
            }

            private void handleStreamEnd() {
                if ("tool_use".equals(stopReason) && !toolUseMap.isEmpty()) {
                    // 构建 assistant 消息，content 为 content block 数组
                    ArrayNode contentBlocks = mapper.createArrayNode();
                    if (contentBuf.length() > 0) {
                        contentBlocks.add(mapper.createObjectNode()
                                .put("type", "text")
                                .put("text", contentBuf.toString()));
                    }
                    for (ToolCallAccum acc : toolUseMap.values()) {
                        ObjectNode toolUseNode = mapper.createObjectNode();
                        toolUseNode.put("type", "tool_use");
                        toolUseNode.put("id", acc.id);
                        toolUseNode.put("name", acc.name);
                        try {
                            toolUseNode.set("input", mapper.readTree(acc.args.toString()));
                        } catch (Exception e) {
                            toolUseNode.putObject("input");
                        }
                        contentBlocks.add(toolUseNode);
                    }

                    ObjectNode assistantMsg = mapper.createObjectNode();
                    assistantMsg.put("role", "assistant");
                    assistantMsg.set("content", contentBlocks);
                    if (reasoningBuf.length() > 0) {
                        assistantMsg.put("reasoning_content", reasoningBuf.toString());
                    }
                    messages.add(assistantMsg);

                    // 执行工具调用，然后继续循环（深度1，非流式）
                    CompletableFuture.runAsync(() -> {
                        ArrayNode resultBlocks = mapper.createArrayNode();
                        for (ToolCallAccum acc : toolUseMap.values()) {
                            try {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> args = mapper.readValue(acc.args.toString(), Map.class);
                                if (mcpClientManager.isApprovalRequired(acc.name)
                                        && !callback.onToolApprovalRequired(acc.name, args)) {
                                    String cancelMsg = "用户取消了操作: " + acc.name + "，会话已中止。";
                                    log.info(cancelMsg);
                                    callback.onError(cancelMsg);
                                    future.complete(null);
                                    return;
                                }
                                String result = mcpClientManager.callTool(acc.name, args);
                                log.info("Anthropic tool-loop 流式工具调用: " + acc.name + " → " + (result != null && result.length() > 200 ? result.substring(0, 200) + "..." : result));
                                callback.onToolCall(acc.name, acc.args.toString(), result, isErrorResult(result));

                                resultBlocks.add(mapper.createObjectNode()
                                        .put("type", "tool_result")
                                        .put("tool_use_id", acc.id)
                                        .put("content", result));
                            } catch (Exception e) {
                                log.warn("执行工具调用失败: " + acc.name, e);
                                callback.onToolCall(acc.name, acc.args.toString(), "执行失败: " + e.getMessage(), true);
                                resultBlocks.add(mapper.createObjectNode()
                                        .put("type", "tool_result")
                                        .put("tool_use_id", acc.id)
                                        .put("content", "执行失败: " + e.getMessage()));
                            }
                        }
                        ObjectNode userMsg = mapper.createObjectNode();
                        userMsg.put("role", "user");
                        userMsg.set("content", resultBlocks);
                        messages.add(userMsg);

                        toolLoopAnthropic(messages, toolsArray, systemPrompt, modelConfig, callback, 1)
                                .thenRun(() -> future.complete(null))
                                .exceptionally(e -> { future.completeExceptionally(e); return null; });
                    }, Runnable::run);
                } else {
                    callback.onComplete();
                    future.complete(null);
                }
            }

            @Override
            public void onClosed(EventSource es) {
                if (!finished) {
                    finished = true;
                    handleStreamEnd();
                }
            }

            @Override
            public void onFailure(EventSource es, Throwable t, okhttp3.Response response) {
                if (t instanceof CancellationException || t instanceof InterruptedException) {
                    future.complete(null);
                    return;
                }
                if (response != null) {
                    try {
                        String errorBody = response.body() != null ? response.body().string() : "";
                        log.warn("Anthropic SSE 流式错误: " + response.code() + "\n" + errorBody);
                        callback.onError("API 错误 (" + response.code() + "): " + extractError(errorBody));
                    } catch (IOException ex) {
                        callback.onError("API 错误 (" + response.code() + ")");
                    }
                } else {
                    log.error("Anthropic SSE 流式请求异常", t);
                    callback.onError("请求异常: " + t.getMessage());
                }
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    private CompletableFuture<Void> toolLoopAnthropic(ArrayNode messages, ArrayNode toolsArray, String systemPrompt, ModelConfig modelConfig, StreamingCallback callback, int depth) {
        if (depth > 22) {
            callback.onError("工具调用次数超过上限(22次)");
            return CompletableFuture.completedFuture(null);
        }

        // 深度0 且启用流式时，走 SSE 流式路径
        if (depth == 0 && modelConfig.isStream()) {
            return toolLoopAnthropicStreaming(messages, toolsArray, systemPrompt, modelConfig, callback);
        }

        ObjectNode body = mapper.createObjectNode();
        body.put("model", modelConfig.getModel());
        body.put("max_tokens", 4096);
        body.put("stream", false);
        if (systemPrompt != null) {
            body.put("system", systemPrompt);
        }
        body.set("messages", messages);
        body.set("tools", toolsArray);

        String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.ANTHROPIC);

        log.info("Anthropic tool-loop 请求体[深度" + depth + "]: " + body.toString());

        Request okReq = new Request.Builder()
                .url(endpoint)
                .header("x-api-key", modelConfig.getApiKey())
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toString(),
                        MediaType.get("application/json; charset=utf-8")))
                .build();

        return executeAsync(okReq)
                .thenCompose(response -> {
                    try {
                        String respBody = response.body().string();
                        if (response.code() != 200) {
                            log.warn("Anthropic tool-loop 错误响应: " + response.code() + "\n" + respBody);
                            callback.onError("API 错误 (" + response.code() + "): " + extractError(respBody));
                            return CompletableFuture.completedFuture(null);
                        }
                        log.info("Anthropic tool-loop 响应[深度" + depth + "]: " + respBody);
                        JsonNode root = mapper.readTree(respBody);
                        String stopReason = root.has("stop_reason") ? root.get("stop_reason").asText("") : "";
                        JsonNode content = root.get("content");

                        if ("tool_use".equals(stopReason) && content != null && content.isArray()) {
                            int toolUseCount = 0;
                            for (JsonNode block : content) {
                                if ("tool_use".equals(block.get("type").asText(""))) {
                                    toolUseCount++;
                                }
                            }
                            if (toolUseCount > 0) {
                                ObjectNode assistantMsg = mapper.createObjectNode();
                                assistantMsg.put("role", "assistant");
                                assistantMsg.set("content", content);
                                if (root.has("reasoning_content") && !root.get("reasoning_content").isNull()) {
                                    assistantMsg.put("reasoning_content", root.get("reasoning_content").asText(""));
                                }
                                messages.add(assistantMsg);

                                ArrayNode resultBlocks = mapper.createArrayNode();
                                for (JsonNode block : content) {
                                    if (!"tool_use".equals(block.get("type").asText(""))) {
                                        continue;
                                    }
                                    String toolUseId = block.get("id").asText("");
                                    String toolName = block.get("name").asText("");
                                    JsonNode input = block.get("input");

                                    @SuppressWarnings("unchecked")
                                    Map<String, Object> args = mapper.convertValue(input, Map.class);

                                    // 检查是否需要人工审批
                                    if (mcpClientManager.isApprovalRequired(toolName)
                                            && !callback.onToolApprovalRequired(toolName, args)) {
                                        String cancelMsg = "用户取消了操作: " + toolName + "，会话已中止。";
                                        log.info(cancelMsg);
                                        callback.onError(cancelMsg);
                                        return CompletableFuture.completedFuture(null);
                                    }

                                    String result = mcpClientManager.callTool(toolName, args);
                                    log.info("Anthropic tool-loop 工具调用[深度" + depth + "]: " + toolName + " → " + (result != null && result.length() > 200 ? result.substring(0, 200) + "..." : result));
                                    callback.onToolCall(toolName, input.toString(), result, isErrorResult(result));

                                    ObjectNode resultBlock = mapper.createObjectNode();
                                    resultBlock.put("type", "tool_result");
                                    resultBlock.put("tool_use_id", toolUseId);
                                    resultBlock.put("content", result);
                                    resultBlocks.add(resultBlock);
                                }

                                ObjectNode userMsg = mapper.createObjectNode();
                                userMsg.put("role", "user");
                                userMsg.set("content", resultBlocks);
                                messages.add(userMsg);

                                return toolLoopAnthropic(messages, toolsArray, systemPrompt, modelConfig, callback, depth + 1);
                            }
                        }

                        if (content != null && content.isArray() && !content.isEmpty()) {
                            StringBuilder sb = new StringBuilder();
                            for (JsonNode block : content) {
                                if ("text".equals(block.get("type").asText(""))) {
                                    sb.append(block.get("text").asText(""));
                                }
                            }
                            String text = sb.toString();
                            if (!text.isEmpty()) {
                                callback.onChunk(text);
                            }
                        }
                        if (root.has("reasoning_content")) {
                            String reasoning = root.get("reasoning_content").asText("");
                            if (!reasoning.isEmpty()) {
                                callback.onReasoningContent(reasoning);
                            }
                        }
                        callback.onComplete();
                        return CompletableFuture.completedFuture(null);
                    } catch (IOException e) {
                        callback.onError("读取响应失败: " + e.getMessage());
                        return CompletableFuture.completedFuture(null);
                    } catch (Exception e) {
                        log.warn( "解析 Anthropic 响应失败", e);
                        callback.onError("解析响应失败: " + e.getMessage());
                        return CompletableFuture.completedFuture(null);
                    }
                })
                .exceptionally(e -> {
                    if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                        return null;
                    }
                    log.error( "Anthropic API 请求异常", e);
                    callback.onError("请求异常: " + e.getCause().getMessage());
                    return null;
                });
    }

}
