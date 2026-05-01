package com.wxwagent.gui;

import lombok.extern.java.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 会话持久化存储工具类。
 * 将会话数据以 JSON 格式存储在 .wxwagent/sessions/ 目录下。
 */
@Log
public class SessionStorage {
    private static final Pattern KV_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern ROLE_PATTERN = Pattern.compile("\"role\"\\s*:\\s*\"(USER|AGENT|SYSTEM)\"");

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
    public static List<MainFrame.Session> loadAll() {
        List<MainFrame.Session> sessions = new ArrayList<>();
        Path dir = sessionsDir();
        if (!Files.exists(dir)) {
            return sessions;
        }
        try (Stream<Path> paths = Files.list(dir)) {
            List<Path> files = paths
                    .filter(p -> p.toString().endsWith(".json"))
                    .sorted((p1, p2) -> {
                        // 按文件名中的数字时间戳降序排序
                        long t1 = extractTimestamp(p1.getFileName().toString());
                        long t2 = extractTimestamp(p2.getFileName().toString());
                        return Long.compare(t2, t1);
                    })
                    .collect(Collectors.toList());
            for (Path file : files) {
                MainFrame.Session session = load(file);
                if (session != null) {
                    sessions.add(session);
                }
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "加载会话列表失败", e);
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
    private static MainFrame.Session load(Path file) {
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String fileId = file.getFileName().toString().replace(".json", "");
            String name = extractString(content, "name");
            if (name == null || name.isEmpty()) {
                name = "会话";
            }
            String createdAt = extractString(content, "createdAt");
            MainFrame.Session session = new MainFrame.Session(name, fileId, createdAt);

            // 解析 messages 数组
            int messagesStart = content.indexOf("\"messages\"");
            if (messagesStart >= 0) {
                int arrStart = content.indexOf('[', messagesStart);
                int arrEnd = content.lastIndexOf(']');
                if (arrStart >= 0 && arrEnd > arrStart) {
                    String arrContent = content.substring(arrStart + 1, arrEnd);
                    List<String> objStrs = splitObjects(arrContent);
                    for (String obj : objStrs) {
                        String roleStr = extractString(obj, "role");
                        String msgContent = extractString(obj, "content");
                        String msgTime = extractString(obj, "time");
                        if (roleStr != null && msgContent != null) {
                            MainFrame.MessageRole role = MainFrame.MessageRole.valueOf(roleStr);
                            session.addMessage(new MainFrame.Message(role, msgContent, msgTime));
                        }
                    }
                }
            }
            return session;
        } catch (Exception e) {
            log.log(Level.WARNING, "加载会话文件失败: " + file, e);
            return null;
        }
    }

    /**
     * 保存会话到磁盘。如果 session 没有 fileId 或 createdAt，会自动生成。
     *
     * @param session 要保存的会话
     */
    public static void save(MainFrame.Session session) {
        try {
            ensureDir();
            if (session.getFileId() == null || session.getFileId().isEmpty()) {
                session.setFileId("session_" + System.currentTimeMillis());
            }
            if (session.getCreatedAt() == null || session.getCreatedAt().isEmpty()) {
                session.setCreatedAt(java.time.LocalDateTime.now().toString());
            }
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"name\": \"").append(escapeJson(session.getName())).append("\",\n");
            sb.append("  \"createdAt\": \"").append(escapeJson(session.getCreatedAt())).append("\",\n");
            sb.append("  \"messages\": [\n");
            List<MainFrame.Message> messages = session.getMessages();
            for (int i = 0; i < messages.size(); i++) {
                MainFrame.Message msg = messages.get(i);
                sb.append("    {\n");
                sb.append("      \"role\": \"").append(msg.getRole().name()).append("\",\n");
                sb.append("      \"content\": \"").append(escapeJson(msg.getContent())).append("\",\n");
                sb.append("      \"time\": \"").append(escapeJson(msg.getTime())).append("\"\n");
                sb.append("    }");
                if (i < messages.size() - 1) {
                    sb.append(",");
                }
                sb.append("\n");
            }
            sb.append("  ]\n");
            sb.append("}\n");
            Path file = sessionsDir().resolve(session.getFileId() + ".json");
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.log(Level.SEVERE, "保存会话失败: " + session.getName(), e);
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
            log.log(Level.WARNING, "删除会话文件失败: " + fileId, e);
        }
    }

    /** 从 JSON 字符串中提取指定 key 的值，支持转义序列并自动反转义。 */
    private static String extractString(String content, String key) {
        Pattern p = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Matcher m = p.matcher(content);
        if (m.find()) {
            return unescapeJson(m.group(1));
        }
        return null;
    }

    /** 反转义 JSON 字符串中的转义字符。 */
    private static String unescapeJson(String s) {
        if (s == null) {
            return null;
        }
        return s.replace("\\\\", "\\")
                .replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t");
    }

    /** 将 JSON 数组内容按顶层对象拆分。 */
    private static List<String> splitObjects(String content) {
        List<String> result = new ArrayList<>();
        int depth = 0;
        int start = -1;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    result.add(content.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return result;
    }

    /** 转义 JSON 字符串中的特殊字符。 */
    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
