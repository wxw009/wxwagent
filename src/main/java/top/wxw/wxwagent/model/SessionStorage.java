package top.wxw.wxwagent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.util.JsonUtils;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 会话持久化存储工具类。
 * 将会话数据以 JSON 格式存储在 .wxwagent/sessions/ 目录下。
 */
@Slf4j
public class SessionStorage {
    private static final ObjectMapper MAPPER = JsonUtils.MAPPER;

    /** 获取会话存储目录路径。 */
    private static Path sessionsDir() {
        String baseDir = System.getProperty("user.dir");
        if (baseDir == null || baseDir.isEmpty()) {
            baseDir = ".";
        }
        return Paths.get(baseDir, ".wxwagent", "sessions");
    }

    /** 确保存储目录存在，不存在则创建。 */
    public static void ensureDir() throws IOException {
        Files.createDirectories(sessionsDir());
    }

    /**
     * 加载所有历史会话，按文件名中的时间戳降序排列（最新的在前）。
     *
     * @return 会话列表
     */
    public static List<Session> loadAll() {
        List<Session> sessions = new ArrayList<>();
        Path dir = sessionsDir();
        if (!Files.exists(dir)) {
            return sessions;
        }
        try (Stream<Path> paths = Files.list(dir)) {
            List<Path> files = paths
                    .filter(p -> p.toString().endsWith(".json"))
                    .sorted((p1, p2) -> {
                        long t1 = extractTimestamp(p1.getFileName().toString());
                        long t2 = extractTimestamp(p2.getFileName().toString());
                        return Long.compare(t2, t1);
                    })
                    .collect(Collectors.toList());
            for (Path file : files) {
                Session session = load(file);
                if (session != null) {
                    sessions.add(session);
                }
            }
        } catch (IOException e) {
            log.warn( "加载会话列表失败", e);
        }
        return sessions;
    }

    /** 从文件名中提取时间戳数字。 */
    private static long extractTimestamp(String filename) {
        try {
            String num = filename.replace("session_", "").replace(".json", "");
            return Long.parseLong(num);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 从单个 JSON 文件加载会话。
     *
     * @param file JSON 文件路径
     * @return 解析后的 Session，失败返回 null
     */
    private static Session load(Path file) {
        try {
            ObjectNode root = (ObjectNode) MAPPER.readTree(file.toFile());
            String fileId = file.getFileName().toString().replace(".json", "");
            String name = root.path("name").asText("会话");
            String createdAt = root.path("createdAt").asText("");
            Session session = new Session(name, fileId, createdAt);
            String sp = root.path("systemPrompt").asText(null);
            if (sp != null && !sp.isEmpty()) {
                session.setSystemPrompt(sp);
            }

            ArrayNode messages = (ArrayNode) root.path("messages");
            for (int i = 0; i < messages.size(); i++) {
                ObjectNode msgObj = (ObjectNode) messages.get(i);
                String roleStr = msgObj.path("role").asText("");
                String content = msgObj.path("content").asText("");
                String msgTime = msgObj.path("time").asText("");
                List<String> imagePaths = new ArrayList<>();
                JsonNode imgNode = msgObj.path("images");
                if (imgNode.isArray()) {
                    for (JsonNode n : imgNode) {
                        imagePaths.add(n.asText());
                    }
                }
                if (!roleStr.isEmpty()) {
                    try {
                        MessageRole role = MessageRole.valueOf(roleStr);
                        Message msg = new Message(role, content, msgTime, imagePaths);
                        if (msgObj.has("reasoningContent")) {
                            msg.setReasoningContent(msgObj.get("reasoningContent").asText(""));
                        }
                        if (msgObj.has("sendToLlm")) {
                            msg.setSendToLlm(msgObj.get("sendToLlm").asBoolean(true));
                        }
                        session.addMessage(msg);
                    } catch (IllegalArgumentException ex) {
                        log.warn( "未知消息角色: " + roleStr);
                    }
                }
            }
            return session;
        } catch (Exception e) {
            log.warn( "加载会话文件失败: " + file, e);
            return null;
        }
    }

    /**
     * 保存会话到磁盘。如果 session 没有 fileId 或 createdAt，会自动生成。
     *
     * @param session 要保存的会话
     */
    public static void save(Session session) {
        try {
            ensureDir();
            if (session.getFileId() == null || session.getFileId().isEmpty()) {
                session.setFileId("session_" + System.currentTimeMillis());
            }
            if (session.getCreatedAt() == null || session.getCreatedAt().isEmpty()) {
                session.setCreatedAt(java.time.LocalDateTime.now().toString());
            }

            ObjectNode root = MAPPER.createObjectNode();
            root.put("name", session.getName());
            root.put("createdAt", session.getCreatedAt());
            if (session.getSystemPrompt() != null && !session.getSystemPrompt().isEmpty()) {
                root.put("systemPrompt", session.getSystemPrompt());
            }
            ArrayNode messages = MAPPER.createArrayNode();
            for (Message msg : session.getMessages()) {
                ObjectNode msgObj = MAPPER.createObjectNode();
                msgObj.put("role", msg.getRole().name());
                msgObj.put("content", msg.getContent());
                msgObj.put("time", msg.getTime());
                if (msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
                    msgObj.put("reasoningContent", msg.getReasoningContent());
                }
                if (msg.getImagePaths() != null && !msg.getImagePaths().isEmpty()) {
                    ArrayNode imgArr = MAPPER.createArrayNode();
                    for (String p : msg.getImagePaths()) {
                        imgArr.add(p);
                    }
                    msgObj.set("images", imgArr);
                }
                if (!msg.isSendToLlm()) {
                    msgObj.put("sendToLlm", false);
                }
                messages.add(msgObj);
            }
            root.set("messages", messages);

            Path file = sessionsDir().resolve(session.getFileId() + ".json");
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), root);
        } catch (IOException e) {
            log.error( "保存会话失败: " + session.getName(), e);
        }
    }

    /**
     * 删除指定 fileId 的会话文件。
     *
     * @param fileId 会话文件 ID
     */
    public static void delete(String fileId) {
        if (fileId == null || fileId.isEmpty()) {
            return;
        }
        try {
            Files.deleteIfExists(sessionsDir().resolve(fileId + ".json"));
        } catch (IOException e) {
            log.warn( "删除会话文件失败: " + fileId, e);
        }
    }
}
