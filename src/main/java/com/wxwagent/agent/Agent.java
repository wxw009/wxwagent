package com.wxwagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxwagent.chat.ChatMessage;
import com.wxwagent.config.ModelConfig;
import com.wxwagent.config.Protocol;
import lombok.extern.java.Log;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * AI Agent 核心处理类，负责根据用户输入和所选模型配置以 SSE 流式方式调用 LLM API。
 */
@Log
public class Agent {

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    private final ObjectMapper mapper = new ObjectMapper();
    private CompletableFuture<Void> currentFuture;

    /**
     * 处理用户输入，异步调用大模型 API，一次性返回完整响应。
     *
     * @param input       用户输入文本
     * @param history     当前会话历史消息
     * @param modelConfig 当前激活的模型配置
     * @param callback    响应回调
     */
    public void process(String input, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        if (modelConfig == null) {
            callback.onError("错误: 未选择模型配置，请先在菜单【模型】中选择一个配置，或在【配置】中添加模型。");
            return;
        }
        if (!modelConfig.isValid()) {
            callback.onError("错误: 当前模型配置不完整，请检查模型名称、API Key 和 Base URL 是否已填写。");
            return;
        }

        switch (modelConfig.getProtocol()) {
            case OPENAI -> currentFuture = requestOpenAI(input, history, modelConfig, callback);
            case ANTHROPIC -> currentFuture = requestAnthropic(input, history, modelConfig, callback);
        }
    }

    /** 取消当前正在进行的请求。 */
    public void cancel() {
        if (currentFuture != null) {
            currentFuture.cancel(true);
            currentFuture = null;
        }
    }

    private CompletableFuture<Void> requestOpenAI(String input, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            for (ChatMessage msg : history) {
                messages.add(mapper.createObjectNode()
                        .put("role", msg.getRole())
                        .put("content", msg.getContent()));
            }
            messages.add(mapper.createObjectNode()
                    .put("role", "user")
                    .put("content", input));

            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("stream", modelConfig.isStream());
            body.set("messages", messages);

            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.OPENAI);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Authorization", "Bearer " + modelConfig.getApiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(120))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();

            log.info("调用 OpenAI API: " + endpoint + ", model=" + modelConfig.getModel() + ", stream=" + modelConfig.isStream());

            if (modelConfig.isStream()) {
                return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
                        .thenAccept(response -> {
                            if (response.statusCode() != 200) {
                                String errorBody = response.body().collect(Collectors.joining("\n"));
                                log.warning("OpenAI API 返回错误: " + response.statusCode() + " " + errorBody);
                                callback.onError("API 错误 (" + response.statusCode() + "): " + extractError(errorBody));
                                return;
                            }
                            try (Stream<String> lines = response.body()) {
                                Iterator<String> it = lines.iterator();
                                while (it.hasNext()) {
                                    String line = it.next();
                                    if (line.startsWith("data: ")) {
                                        String data = line.substring(6);
                                        if ("[DONE]".equals(data)) {
                                            callback.onComplete();
                                            return;
                                        }
                                        String chunk = extractOpenAiChunk(data);
                                        if (chunk != null && !chunk.isEmpty()) {
                                            callback.onChunk(chunk);
                                        }
                                    }
                                }
                                callback.onComplete();
                            } catch (Exception e) {
                                log.log(Level.WARNING, "处理 OpenAI 流式响应失败", e);
                                callback.onError("处理流式响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.log(Level.SEVERE, "OpenAI API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            } else {
                return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                        .thenAccept(response -> {
                            if (response.statusCode() != 200) {
                                String errorBody = response.body();
                                log.warning("OpenAI API 返回错误: " + response.statusCode() + " " + errorBody);
                                callback.onError("API 错误 (" + response.statusCode() + "): " + extractError(errorBody));
                                return;
                            }
                            try {
                                JsonNode root = mapper.readTree(response.body());
                                JsonNode choices = root.get("choices");
                                if (choices != null && choices.isArray() && !choices.isEmpty()) {
                                    JsonNode message = choices.get(0).get("message");
                                    if (message != null && message.has("content")) {
                                        String content = message.get("content").asText("");
                                        if (!content.isEmpty()) {
                                            callback.onChunk(content);
                                        }
                                    }
                                }
                                callback.onComplete();
                            } catch (Exception e) {
                                log.log(Level.WARNING, "解析 OpenAI 响应失败", e);
                                callback.onError("解析响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.log(Level.SEVERE, "OpenAI API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            }
        } catch (Exception e) {
            log.log(Level.SEVERE, "构造 OpenAI 请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private CompletableFuture<Void> requestAnthropic(String input, List<ChatMessage> history, ModelConfig modelConfig, StreamingCallback callback) {
        try {
            ArrayNode messages = mapper.createArrayNode();
            String systemPrompt = null;
            for (ChatMessage msg : history) {
                if ("system".equals(msg.getRole())) {
                    systemPrompt = msg.getContent();
                    continue;
                }
                messages.add(mapper.createObjectNode()
                        .put("role", msg.getRole())
                        .put("content", msg.getContent()));
            }
            messages.add(mapper.createObjectNode()
                    .put("role", "user")
                    .put("content", input));

            ObjectNode body = mapper.createObjectNode();
            body.put("model", modelConfig.getModel());
            body.put("max_tokens", 4096);
            body.put("stream", modelConfig.isStream());
            if (systemPrompt != null) {
                body.put("system", systemPrompt);
            }
            body.set("messages", messages);

            String endpoint = buildEndpoint(modelConfig.getBaseUrl(), Protocol.ANTHROPIC);

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("x-api-key", modelConfig.getApiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(120))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));

            HttpRequest request = builder.build();

            log.info("调用 Anthropic API: " + endpoint + ", model=" + modelConfig.getModel() + ", stream=" + modelConfig.isStream());

            if (modelConfig.isStream()) {
                return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
                        .thenAccept(response -> {
                            if (response.statusCode() != 200) {
                                String errorBody = response.body().collect(Collectors.joining("\n"));
                                log.warning("Anthropic API 返回错误: " + response.statusCode() + " " + errorBody);
                                callback.onError("API 错误 (" + response.statusCode() + "): " + extractError(errorBody));
                                return;
                            }
                            try (Stream<String> lines = response.body()) {
                                Iterator<String> it = lines.iterator();
                                while (it.hasNext()) {
                                    String line = it.next();
                                    if (line.startsWith("data: ")) {
                                        String data = line.substring(6);
                                        if (data.contains("\"type\":\"message_stop\"")) {
                                            callback.onComplete();
                                            return;
                                        }
                                        String chunk = extractAnthropicChunk(data);
                                        if (chunk != null && !chunk.isEmpty()) {
                                            callback.onChunk(chunk);
                                        }
                                    }
                                }
                                callback.onComplete();
                            } catch (Exception e) {
                                log.log(Level.WARNING, "处理 Anthropic 流式响应失败", e);
                                callback.onError("处理流式响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.log(Level.SEVERE, "Anthropic API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            } else {
                return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                        .thenAccept(response -> {
                            if (response.statusCode() != 200) {
                                String errorBody = response.body();
                                log.warning("Anthropic API 返回错误: " + response.statusCode() + " " + errorBody);
                                callback.onError("API 错误 (" + response.statusCode() + "): " + extractError(errorBody));
                                return;
                            }
                            try {
                                JsonNode root = mapper.readTree(response.body());
                                JsonNode content = root.get("content");
                                if (content != null && content.isArray() && !content.isEmpty()) {
                                    String text = content.get(0).get("text").asText("");
                                    if (!text.isEmpty()) {
                                        callback.onChunk(text);
                                    }
                                }
                                callback.onComplete();
                            } catch (Exception e) {
                                log.log(Level.WARNING, "解析 Anthropic 响应失败", e);
                                callback.onError("解析响应失败: " + e.getMessage());
                            }
                        })
                        .exceptionally(e -> {
                            if (e instanceof CancellationException || (e.getCause() != null && e.getCause() instanceof CancellationException)) {
                                return null;
                            }
                            log.log(Level.SEVERE, "Anthropic API 请求异常", e);
                            callback.onError("请求异常: " + e.getCause().getMessage());
                            return null;
                        });
            }
        } catch (Exception e) {
            log.log(Level.SEVERE, "构造 Anthropic 请求失败", e);
            callback.onError("请求失败: " + e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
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
                    return delta.get("content").asText("");
                }
            }
        } catch (Exception e) {
            log.log(Level.FINE, "解析 OpenAI SSE chunk 失败: " + data, e);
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
                    return delta.get("text").asText("");
                }
            }
        } catch (Exception e) {
            log.log(Level.FINE, "解析 Anthropic SSE chunk 失败: " + data, e);
        }
        return null;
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
                    log.log(Level.WARNING, "生成标题失败", e);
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
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Authorization", "Bearer " + modelConfig.getApiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        if (response.statusCode() != 200) {
                            log.warning("生成标题 API 错误: " + response.statusCode() + " " + response.body());
                            return null;
                        }
                        try {
                            JsonNode root = mapper.readTree(response.body());
                            JsonNode choices = root.get("choices");
                            if (choices != null && choices.isArray() && !choices.isEmpty()) {
                                JsonNode message = choices.get(0).get("message");
                                if (message != null && message.has("content")) {
                                    return message.get("content").asText("").trim();
                                }
                            }
                        } catch (Exception e) {
                            log.log(Level.WARNING, "解析标题响应失败", e);
                        }
                        return null;
                    });
        } catch (Exception e) {
            log.log(Level.SEVERE, "构造标题请求失败", e);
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
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("x-api-key", modelConfig.getApiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
            HttpRequest request = builder.build();
            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> {
                        if (response.statusCode() != 200) {
                            log.warning("生成标题 API 错误: " + response.statusCode() + " " + response.body());
                            return null;
                        }
                        try {
                            JsonNode root = mapper.readTree(response.body());
                            JsonNode content = root.get("content");
                            if (content != null && content.isArray() && !content.isEmpty()) {
                                return content.get(0).get("text").asText("").trim();
                            }
                        } catch (Exception e) {
                            log.log(Level.WARNING, "解析标题响应失败", e);
                        }
                        return null;
                    });
        } catch (Exception e) {
            log.log(Level.SEVERE, "构造标题请求失败", e);
            return CompletableFuture.completedFuture(null);
        }
    }
}
