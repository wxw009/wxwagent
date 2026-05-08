package top.wxw.wxwagent.config;

import top.wxw.wxwagent.mcp.McpServerConfig;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用全局配置管理类，支持多模型配置和当前激活模型切换。
 * 配置数据持久化在 .wxwagent/config.json 文件中。
 */
@Slf4j
public class Config {

    private String workspace = ".";
    private String activeModel = "";
    private final List<ModelConfig> models = new ArrayList<>();
    private final List<McpServerConfig> mcpServers = new ArrayList<>();

    private static final Pattern KV_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");

    public String getWorkspace() {
        return workspace;
    }

    public void setWorkspace(String workspace) {
        this.workspace = workspace;
    }

    public String getActiveModel() {
        return activeModel;
    }

    public void setActiveModel(String activeModel) {
        this.activeModel = activeModel;
    }

    public List<ModelConfig> getModels() {
        return models;
    }

    public List<McpServerConfig> getMcpServers() {
        return mcpServers;
    }

    /**
     * 获取当前激活的模型配置。
     * 如果未设置或找不到，则返回列表中的第一个配置。
     *
     * @return 当前激活的 ModelConfig，列表为空时返回 null
     */
    public ModelConfig getActiveModelConfig() {
        for (ModelConfig m : models) {
            if (m.getName().equals(activeModel)) {
                return m;
            }
        }
        if (!models.isEmpty()) {
            return models.get(0);
        }
        return null;
    }

    /**
     * 获取配置存储目录路径。
     */
    private static Path configDir() {
        String baseDir = System.getProperty("user.dir");
        if (baseDir == null || baseDir.isEmpty()) {
            baseDir = ".";
        }
        return Paths.get(baseDir, ".wxwagent");
    }

    /**
     * 获取配置文件路径。
     */
    private static Path configFile() {
        return configDir().resolve("config.json");
    }

    /**
     * 确保配置目录存在。
     */
    public static void ensureDir() throws IOException {
        Files.createDirectories(configDir());
    }

    /**
     * 从磁盘加载配置，兼容旧版单模型配置格式（自动迁移）。
     *
     * @return 加载后的 Config 实例
     */
    public static Config load() {
        Config cfg = new Config();
        Path file = configFile();
        if (Files.exists(file)) {
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);

                // 1. 先解析 models 数组，避免后续 KV_PATTERN 误匹配嵌套字段
                int modelsStart = content.indexOf("\"models\"");
                if (modelsStart >= 0) {
                    int arrStart = content.indexOf('[', modelsStart);
                    int arrEnd = findMatchingBracket(content, arrStart);
                    if (arrStart >= 0 && arrEnd > arrStart) {
                        String arrContent = content.substring(arrStart + 1, arrEnd);
                        List<String> objStrs = splitObjects(arrContent);
                        for (String obj : objStrs) {
                            ModelConfig mc = new ModelConfig();
                            String name = extractString(obj, "name");
                            String protocol = extractString(obj, "protocol");
                            String model = extractString(obj, "model");
                            String apiKey = extractString(obj, "apiKey");
                            String baseUrl = extractString(obj, "baseUrl");
                            Boolean stream = extractBoolean(obj, "stream");
                            if (name != null) mc.setName(name);
                            if (protocol != null) mc.setProtocol(Protocol.fromString(protocol));
                            if (model != null) mc.setModel(model);
                            if (apiKey != null) mc.setApiKey(apiKey);
                            if (baseUrl != null) mc.setBaseUrl(baseUrl);
                            if (stream != null) mc.setStream(stream);
                            cfg.models.add(mc);
                        }
                    }
                }

                // 2. 解析 mcpServers 数组
                int mcpStart = content.indexOf("\"mcpServers\"");
                if (mcpStart >= 0) {
                    int arrStart = content.indexOf('[', mcpStart);
                    int arrEnd = findMatchingBracket(content, arrStart);
                    if (arrStart >= 0 && arrEnd > arrStart) {
                        String arrContent = content.substring(arrStart + 1, arrEnd);
                        List<String> objStrs = splitObjects(arrContent);
                        for (String obj : objStrs) {
                            McpServerConfig mcp = new McpServerConfig();
                            String name = extractString(obj, "name");
                            String transport = extractString(obj, "transport");
                            String command = extractString(obj, "command");
                            String url = extractString(obj, "url");
                            Boolean enabled = extractBoolean(obj, "enabled");
                            if (name != null) mcp.setName(name);
                            if (transport != null) {
                                try {
                                    mcp.setTransport(McpServerConfig.TransportType.valueOf(transport.toUpperCase()));
                                } catch (IllegalArgumentException ignored) {
                                }
                            }
                            if (command != null) mcp.setCommand(command);
                            if (url != null) mcp.setUrl(url);
                            if (enabled != null) mcp.setEnabled(enabled);
                            Boolean builtin = extractBoolean(obj, "builtin");
                            String builtinType = extractString(obj, "builtinType");
                            if (builtin != null) mcp.setBuiltin(builtin);
                            if (builtinType != null) mcp.setBuiltinType(builtinType);
                            // 解析 env 对象
                            Map<String, String> env = extractStringMap(obj, "env");
                            if (env != null) mcp.setEnv(env);
                            cfg.mcpServers.add(mcp);
                        }
                    }
                }

                // 3. 解析顶层字段（workspace / activeModel）
                Matcher m = KV_PATTERN.matcher(content);
                while (m.find()) {
                    String key = m.group(1);
                    String value = m.group(2);
                    switch (key) {
                        case "workspace" -> cfg.workspace = value;
                        case "activeModel" -> cfg.activeModel = value;
                    }
                }

                // 3. 旧版迁移：没有 models 数组时才从旧字段创建默认配置
                if (cfg.models.isEmpty()) {
                    String model = extractString(content, "model");
                    String apiKey = extractString(content, "api_key");
                    if (apiKey == null) apiKey = extractString(content, "apiKey");
                    String baseUrl = extractString(content, "base_url");
                    if (baseUrl == null) baseUrl = extractString(content, "baseUrl");
                    if (model != null || apiKey != null || baseUrl != null) {
                        ModelConfig mc = new ModelConfig();
                        mc.setName("默认配置");
                        mc.setProtocol(Protocol.OPENAI);
                        mc.setModel(model != null ? model : "");
                        mc.setApiKey(apiKey != null ? apiKey : "");
                        mc.setBaseUrl(baseUrl != null ? baseUrl : "");
                        cfg.models.add(mc);
                    }
                }

                // 4. 补全第一个模型的缺失信息
                if (!cfg.models.isEmpty() && cfg.models.get(0).getName().isEmpty()) {
                    cfg.models.get(0).setName("默认配置");
                    cfg.models.get(0).setProtocol(Protocol.OPENAI);
                }
                if (!cfg.models.isEmpty()) {
                    boolean exists = cfg.models.stream().anyMatch(mc -> mc.getName().equals(cfg.activeModel));
                    if (cfg.activeModel.isEmpty() || !exists) {
                        cfg.activeModel = cfg.models.get(0).getName();
                    }
                }

            } catch (IOException e) {
                log.warn("加载配置文件失败", e);
            }
        }
        // 自动注入内置 Playwright MCP 配置（如果不存在）
        if (cfg.mcpServers.stream().noneMatch(s -> "playwright".equals(s.getBuiltinType()))) {
            cfg.mcpServers.add(McpServerConfig.builder()
                    .name("Playwright")
                    .builtin(true)
                    .builtinType("playwright")
                    .enabled(true)
                    .build());
        }
        // 自动注入内置 FileSystem MCP 配置（如果不存在）
        if (cfg.mcpServers.stream().noneMatch(s -> "filesystem".equals(s.getBuiltinType()))) {
            cfg.mcpServers.add(McpServerConfig.builder()
                    .name("FileSystem")
                    .builtin(true)
                    .builtinType("filesystem")
                    .enabled(true)
                    .build());
        }
        return cfg;
    }

    /**
     * 将当前配置保存到磁盘。
     *
     * @throws IOException 当文件写入失败时抛出
     */
    public void save() throws IOException {
        ensureDir();
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"workspace\": \"").append(escapeJson(workspace)).append("\",\n");
        sb.append("  \"activeModel\": \"").append(escapeJson(activeModel)).append("\",\n");
        sb.append("  \"models\": [\n");
        for (int i = 0; i < models.size(); i++) {
            ModelConfig mc = models.get(i);
            sb.append("    {\n");
            sb.append("      \"name\": \"").append(escapeJson(mc.getName())).append("\",\n");
            sb.append("      \"protocol\": \"").append(escapeJson(mc.getProtocol().name().toLowerCase())).append("\",\n");
            sb.append("      \"model\": \"").append(escapeJson(mc.getModel())).append("\",\n");
            sb.append("      \"apiKey\": \"").append(escapeJson(mc.getApiKey())).append("\",\n");
            sb.append("      \"baseUrl\": \"").append(escapeJson(mc.getBaseUrl())).append("\",\n");
            sb.append("      \"stream\": ").append(mc.isStream()).append("\n");
            sb.append("    }");
            if (i < models.size() - 1) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append("  ],\n");
        sb.append("  \"mcpServers\": [\n");
        for (int i = 0; i < mcpServers.size(); i++) {
            McpServerConfig mcp = mcpServers.get(i);
            sb.append("    {\n");
            sb.append("      \"name\": \"").append(escapeJson(mcp.getName())).append("\",\n");
            sb.append("      \"transport\": \"").append(escapeJson(mcp.getTransport() != null ? mcp.getTransport().name() : "STDIO")).append("\",\n");
            sb.append("      \"command\": \"").append(escapeJson(mcp.getCommand() != null ? mcp.getCommand() : "")).append("\",\n");
            sb.append("      \"url\": \"").append(escapeJson(mcp.getUrl() != null ? mcp.getUrl() : "")).append("\",\n");
            sb.append("      \"enabled\": ").append(mcp.isEnabled()).append(",\n");
            if (mcp.isBuiltin()) {
                sb.append("      \"builtin\": true,\n");
                if (mcp.getBuiltinType() != null) {
                    sb.append("      \"builtinType\": \"").append(escapeJson(mcp.getBuiltinType())).append("\",\n");
                }
            }
            sb.append("      \"env\": {");
            Map<String, String> env = mcp.getEnv();
            if (env != null && !env.isEmpty()) {
                int j = 0;
                for (Map.Entry<String, String> entry : env.entrySet()) {
                    sb.append("\"").append(escapeJson(entry.getKey())).append("\": \"").append(escapeJson(entry.getValue())).append("\"");
                    if (j < env.size() - 1) sb.append(", ");
                    j++;
                }
            }
            sb.append("}\n");
            sb.append("    }");
            if (i < mcpServers.size() - 1) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(configFile(), sb.toString(), StandardCharsets.UTF_8);
    }

    /**
     * 查找与指定 '[' 位置匹配的 ']' 位置。
     */
    private static int findMatchingBracket(String content, int openIdx) {
        if (openIdx < 0 || openIdx >= content.length() || content.charAt(openIdx) != '[') {
            return -1;
        }
        int depth = 1;
        for (int i = openIdx + 1; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 从 JSON 字符串中提取指定 key 的值。
     */
    private static String extractString(String content, String key) {
        Pattern p = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"");
        Matcher m = p.matcher(content);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    /**
     * 从 JSON 字符串中提取指定 key 的布尔值。
     */
    private static Boolean extractBoolean(String content, String key) {
        Pattern p = Pattern.compile("\"" + key + "\"\\s*:\\s*(true|false)");
        Matcher m = p.matcher(content);
        if (m.find()) {
            return Boolean.parseBoolean(m.group(1));
        }
        return null;
    }

    /**
     * 从 JSON 字符串中提取指定 key 的嵌套字符串对象 {\"k\":\"v\", ...}。
     */
    private static Map<String, String> extractStringMap(String content, String key) {
        Pattern p = Pattern.compile("\"" + key + "\"\\s*:\\s*\\{(.*?)\\}");
        Matcher m = p.matcher(content);
        if (m.find()) {
            Map<String, String> map = new HashMap<>();
            String inner = m.group(1);
            Pattern kv = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");
            Matcher kvm = kv.matcher(inner);
            while (kvm.find()) {
                map.put(kvm.group(1), kvm.group(2));
            }
            return map;
        }
        return null;
    }

    /**
     * 将 JSON 数组内容按顶层对象拆分。
     */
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

    /**
     * 转义 JSON 字符串中的特殊字符。
     */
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
