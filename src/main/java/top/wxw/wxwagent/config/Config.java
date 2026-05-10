package top.wxw.wxwagent.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import top.wxw.wxwagent.mcp.McpServerConfig;
import top.wxw.wxwagent.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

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
    private final List<SystemPromptConfig> systemPrompts = new ArrayList<>();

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

    public List<SystemPromptConfig> getSystemPrompts() {
        return systemPrompts;
    }

    /**
     * 获取当前激活的模型配置。
     * 如果未设置或找不到，则返回列表中的第一个配置。
     *
     * @return 当前激活的 ModelConfig，列表为空时返回 null
     */
    @JsonIgnore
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

    private static Path configDir() {
        String baseDir = System.getProperty("user.dir");
        if (baseDir == null || baseDir.isEmpty()) {
            baseDir = ".";
        }
        return Paths.get(baseDir, ".wxwagent");
    }

    private static Path configFile() {
        return configDir().resolve("config.json");
    }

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
                ObjectMapper mapper = JsonUtils.MAPPER;
                JsonNode root = mapper.readTree(file.toFile());

                cfg.workspace = root.path("workspace").asText(".");
                cfg.activeModel = root.path("activeModel").asText("");

                JsonNode modelsNode = root.path("models");
                if (modelsNode.isArray()) {
                    for (JsonNode node : modelsNode) {
                        try {
                            cfg.models.add(mapper.treeToValue(node, ModelConfig.class));
                        } catch (Exception e) {
                            log.warn("解析模型配置失败: {}", node, e);
                        }
                    }
                }

                JsonNode mcpNode = root.path("mcpServers");
                if (mcpNode.isArray()) {
                    for (JsonNode node : mcpNode) {
                        try {
                            cfg.mcpServers.add(mapper.treeToValue(node, McpServerConfig.class));
                        } catch (Exception e) {
                            log.warn("解析 MCP 服务器配置失败: {}", node, e);
                        }
                    }
                }

                JsonNode spNode = root.path("systemPrompts");
                if (spNode.isArray()) {
                    for (JsonNode node : spNode) {
                        try {
                            cfg.systemPrompts.add(mapper.treeToValue(node, SystemPromptConfig.class));
                        } catch (Exception e) {
                            log.warn("解析系统提示词配置失败: {}", node, e);
                        }
                    }
                }

                // 旧版迁移：没有 models 数组时才从旧字段创建默认配置
                if (cfg.models.isEmpty()) {
                    String model = root.path("model").asText(null);
                    if (model == null) model = root.path("model").asText(null);
                    String apiKey = root.path("api_key").asText(null);
                    if (apiKey == null) apiKey = root.path("apiKey").asText(null);
                    String baseUrl = root.path("base_url").asText(null);
                    if (baseUrl == null) baseUrl = root.path("baseUrl").asText(null);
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

                // 补全第一个模型的缺失信息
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
        // 移除旧版内置提示词（始终从 resources 加载最新内容）
        cfg.systemPrompts.removeIf(SystemPromptConfig::isBuiltin);
        try (java.io.InputStream is = Config.class.getClassLoader().getResourceAsStream("default-system-prompt.md")) {
            if (is != null) {
                String content = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                SystemPromptConfig builtin = new SystemPromptConfig("默认助手", content.trim());
                builtin.setBuiltin(true);
                cfg.systemPrompts.add(0, builtin);
            } else {
                log.warn("未找到默认系统提示词资源文件");
            }
        } catch (Exception e) {
            log.warn("加载默认系统提示词失败", e);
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
        // 保存时不写入内置提示词（始终从 resources 加载）
        List<SystemPromptConfig> builtins = new ArrayList<>(this.systemPrompts);
        builtins.removeIf(sp -> !sp.isBuiltin());
        this.systemPrompts.removeIf(SystemPromptConfig::isBuiltin);
        try {
            JsonUtils.MAPPER.writerWithDefaultPrettyPrinter().writeValue(configFile().toFile(), this);
        } finally {
            this.systemPrompts.addAll(0, builtins);
        }
    }
}
