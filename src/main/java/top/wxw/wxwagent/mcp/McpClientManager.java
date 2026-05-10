package top.wxw.wxwagent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.mcp.builtin.BuiltinMcpProvider;
import top.wxw.wxwagent.mcp.builtin.FileSystemBuiltinMcpProvider;
import top.wxw.wxwagent.mcp.builtin.PlaywrightBuiltinMcpProvider;
import top.wxw.wxwagent.util.JsonUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;


/**
 * MCP 客户端管理器，负责连接多个 MCP Server、发现工具、执行工具调用。
 * 支持 stdio、SSE、streamable 三种传输方式。
 */
@Slf4j
public class McpClientManager {

    private static final int INIT_TIMEOUT_SECONDS = 30;

    private final McpJsonMapper jsonMapper = new JacksonMcpJsonMapper(JsonUtils.MAPPER);
    private final Map<String, McpSyncClient> clients = new ConcurrentHashMap<>();
    private final Map<String, BuiltinMcpProvider> builtinProviders = new ConcurrentHashMap<>();
    private final Map<String, String> toolToServer = new ConcurrentHashMap<>();
    private final Map<String, String> builtinToolToProvider = new ConcurrentHashMap<>();
    private final Map<String, Boolean> toolApprovalRequired = new ConcurrentHashMap<>();
    private volatile String lastError;

    /**
     * 根据配置连接所有启用的 MCP Server。
     */
    public void connectAll(List<McpServerConfig> configs) {
        disconnectAll();
        lastError = null;
        if (configs == null || configs.isEmpty()) {
            return;
        }
        for (McpServerConfig cfg : configs) {
            if (!cfg.isEnabled()) {
                continue;
            }
            if (cfg.isBuiltin()) {
                connectBuiltin(cfg);
                continue;
            }
            try {
                log.info("正在连接 MCP Server: " + cfg.getName() + " [" + cfg.getTransport() + "]");
                String resolvedCommand = null;
                if (cfg.getTransport() == McpServerConfig.TransportType.STDIO) {
                    log.info("  命令: " + cfg.getCommand());
                    log.info("  env: " + (cfg.getEnv() != null ? cfg.getEnv() : "{}"));
                    resolvedCommand = validateStdioCommand(cfg);
                } else {
                    log.info("  URL: " + cfg.getUrl());
                }
                McpSyncClient client = createClient(cfg, resolvedCommand);
                client.initialize();
                clients.put(cfg.getName(), client);
                log.info("MCP Server 连接成功: " + cfg.getName());
            } catch (Exception e) {
                lastError = buildFailureDetail(cfg, e);
                log.error( "MCP Server 连接失败: " + cfg.getName() + " [" + cfg.getTransport() + "]\n" + lastError);
            }
        }
    }

    private void connectBuiltin(McpServerConfig cfg) {
        try {
            log.info("正在初始化内置 MCP Provider: " + cfg.getName());
            BuiltinMcpProvider provider = createBuiltinProvider(cfg);
            provider.init();
            builtinProviders.put(cfg.getName(), provider);
            log.info("内置 MCP Provider 初始化成功: " + cfg.getName());
        } catch (Exception e) {
            lastError = "内置 Provider 初始化失败: " + cfg.getName() + "\n" + e.getMessage();
            log.error("内置 MCP Provider 初始化失败: " + cfg.getName(), e);
        }
    }

    private BuiltinMcpProvider createBuiltinProvider(McpServerConfig cfg) {
        if ("playwright".equals(cfg.getBuiltinType())) {
            return new PlaywrightBuiltinMcpProvider();
        }
        if ("filesystem".equals(cfg.getBuiltinType())) {
            return new FileSystemBuiltinMcpProvider();
        }
        throw new IllegalArgumentException("未知的内置 Provider 类型: " + cfg.getBuiltinType());
    }

    /**
     * 断开所有 MCP Server 连接。
     */
    public void disconnectAll() {
        for (Map.Entry<String, McpSyncClient> entry : clients.entrySet()) {
            try {
                entry.getValue().closeGracefully();
                log.info("MCP Server 已断开: " + entry.getKey());
            } catch (Exception e) {
                log.warn( "断开 MCP Server 失败: " + entry.getKey(), e);
            }
        }
        clients.clear();
        toolToServer.clear();
        for (Map.Entry<String, BuiltinMcpProvider> entry : builtinProviders.entrySet()) {
            try {
                entry.getValue().close();
                log.info("内置 MCP Provider 已关闭: " + entry.getKey());
            } catch (Exception e) {
                log.warn( "关闭内置 MCP Provider 失败: " + entry.getKey(), e);
            }
        }
        builtinProviders.clear();
        builtinToolToProvider.clear();
        toolApprovalRequired.clear();
    }

    /**
     * 获取所有已连接 Server 的 tools 聚合列表。
     */
    public List<McpTool> listAllTools() {
        List<McpTool> result = new ArrayList<>();
        toolToServer.clear();
        builtinToolToProvider.clear();
        toolApprovalRequired.clear();
        for (Map.Entry<String, McpSyncClient> entry : clients.entrySet()) {
            String serverName = entry.getKey();
            McpSyncClient client = entry.getValue();
            try {
                McpSchema.ListToolsResult toolsResult = client.listTools();
                if (toolsResult != null && toolsResult.tools() != null) {
                    for (McpSchema.Tool tool : toolsResult.tools()) {
                        String qualified = serverName + "-" + tool.name();
                        McpTool mt = new McpTool();
                        mt.setServerName(serverName);
                        mt.setOriginalName(tool.name());
                        mt.setQualifiedName(qualified);
                        mt.setDescription(tool.description());
                        mt.setInputSchema(tool.inputSchema());
                        result.add(mt);
                        toolToServer.put(qualified, serverName);
                    }
                }
            } catch (Exception e) {
                log.warn( "获取 tools 失败: " + serverName, e);
            }
        }
        for (Map.Entry<String, BuiltinMcpProvider> entry : builtinProviders.entrySet()) {
            String providerName = entry.getKey();
            BuiltinMcpProvider provider = entry.getValue();
            try {
                for (McpTool tool : provider.listTools()) {
                    result.add(tool);
                    builtinToolToProvider.put(tool.getQualifiedName(), providerName);
                    if (tool.isRequiresApproval()) {
                        toolApprovalRequired.put(tool.getQualifiedName(), true);
                    }
                }
            } catch (Exception e) {
                log.warn( "获取内置 tools 失败: " + providerName, e);
            }
        }
        return result;
    }

    /**
     * 调用指定名称的工具。
     *
     * @param qualifiedName 全局唯一工具名（serverName/toolName）
     * @param args          参数
     * @return 工具调用结果文本
     */
    public String callTool(String qualifiedName, Map<String, Object> args) {
        String serverName = toolToServer.get(qualifiedName);
        if (serverName == null) {
            int dash = qualifiedName.indexOf('-');
            if (dash > 0) {
                serverName = qualifiedName.substring(0, dash);
            }
        }
        if (serverName != null && clients.containsKey(serverName)) {
            McpSyncClient client = clients.get(serverName);
            String toolName = qualifiedName.substring(qualifiedName.indexOf('-') + 1);
            try {
                McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(toolName, args);
                McpSchema.CallToolResult result = client.callTool(request);
                return extractToolResultText(result);
            } catch (Exception e) {
                log.error( "调用 tool 失败: " + qualifiedName, e);
                return "调用工具失败: " + e.getMessage();
            }
        }
        String providerName = builtinToolToProvider.get(qualifiedName);
        if (providerName == null) {
            int dash = qualifiedName.indexOf('-');
            if (dash > 0) {
                providerName = qualifiedName.substring(0, dash);
            }
        }
        BuiltinMcpProvider provider = providerName != null ? builtinProviders.get(providerName) : null;
        if (provider != null) {
            String toolName = qualifiedName.substring(qualifiedName.indexOf('-') + 1);
            return provider.callTool(toolName, args);
        }
        return "错误: MCP Server 或 Provider '" + (serverName != null ? serverName : providerName) + "' 未连接";
    }

    /** 从 CallToolResult 中提取文本内容。 */
    private String extractToolResultText(McpSchema.CallToolResult result) {
        if (result == null || result.content() == null || result.content().isEmpty()) {
            return "(工具未返回内容)";
        }
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent text) {
                sb.append(text.text()).append("\n");
            } else {
                sb.append(content.toString()).append("\n");
            }
        }
        return sb.toString().trim();
    }

    /**
     * 获取当前已连接的 Server 数量。
     */
    public int getConnectedCount() {
        return clients.size() + builtinProviders.size();
    }

    /**
     * 检查指定工具是否需要人工审批才能执行。
     */
    public boolean isApprovalRequired(String qualifiedName) {
        return toolApprovalRequired.containsKey(qualifiedName);
    }

    /**
     * 获取最后一次连接失败的错误详情，如果没有失败则返回 null。
     */
    public String getLastError() {
        return lastError;
    }

    private McpSyncClient createClient(McpServerConfig cfg, String resolvedCommand) {
        return switch (cfg.getTransport()) {
            case STDIO -> createStdioClient(cfg, resolvedCommand);
            case SSE -> createSseClient(cfg);
            case STREAMABLE -> createStreamableClient(cfg);
        };
    }

    private McpSyncClient createStdioClient(McpServerConfig cfg, String resolvedCommand) {
        String[] parts = parseCommand(cfg.getCommand());
        // 用解析后的完整路径替换命令名
        if (resolvedCommand != null && !resolvedCommand.isEmpty()) {
            parts[0] = resolvedCommand;
        }
        log.info("  解析后的命令: " + java.util.Arrays.toString(parts));
        ServerParameters.Builder builder = ServerParameters.builder(parts[0]);
        if (parts.length > 1) {
            builder.args(java.util.Arrays.copyOfRange(parts, 1, parts.length));
        }
        if (cfg.getEnv() != null && !cfg.getEnv().isEmpty()) {
            builder.env(cfg.getEnv());
        }
        StdioClientTransport transport = new StdioClientTransport(builder.build(), jsonMapper);
        return McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .initializationTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .build();
    }

    private McpSyncClient createSseClient(McpServerConfig cfg) {
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(cfg.getUrl()).build();
        return McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .initializationTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .build();
    }

    private McpSyncClient createStreamableClient(McpServerConfig cfg) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(cfg.getUrl()).build();
        return McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .initializationTimeout(Duration.ofSeconds(INIT_TIMEOUT_SECONDS))
                .build();
    }

    /**
     * 解析命令的完整路径（用 where/which），找不到时抛出异常。
     * 返回解析后的完整可执行文件路径。
     */
    private String resolveCommandPath(String baseCmd) throws Exception {
        String whereCmd = isWindowsWin() ? "where" : "which";
        ProcessBuilder wherePb = new ProcessBuilder(whereCmd, baseCmd);
        wherePb.redirectErrorStream(true);
        Process whereP = wherePb.start();
        boolean whereDone = whereP.waitFor(10, TimeUnit.SECONDS);
        String whereOutput = whereDone ? new String(whereP.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim() : "";
        if (!whereDone || whereP.exitValue() != 0 || whereOutput.isEmpty()) {
            throw new IllegalArgumentException(
                "找不到命令 '" + baseCmd + "'，请确认已安装并加入 PATH 环境变量。\n\n" +
                "排查建议:\n" +
                "1. 打开终端 (cmd/PowerShell) 输入: " + baseCmd + " --version\n" +
                "2. 如提示找不到命令，请确认该命令已正确安装");
        }
        // Windows 上 where 可能返回多行（如 npx 和 npx.cmd），优先选可执行扩展名
        String[] lines = whereOutput.split("\r?\n");
        String resolvedPath = lines[0].trim();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.endsWith(".exe") || trimmed.endsWith(".cmd") || trimmed.endsWith(".bat")) {
                resolvedPath = trimmed;
                break;
            }
        }
        log.info("  命令路径: " + resolvedPath);
        return resolvedPath;
    }

    /** 预检 STDIO 命令是否可用。返回解析后的完整路径用于后续执行。 */
    private String validateStdioCommand(McpServerConfig cfg) throws Exception {
        String[] parts = parseCommand(cfg.getCommand());
        String baseCmd = parts[0];
        if (baseCmd.isEmpty()) {
            throw new IllegalArgumentException("命令为空");
        }

        String resolvedPath = resolveCommandPath(baseCmd);

        // 测试命令是否可执行（使用完整路径）
        ProcessBuilder testPb = new ProcessBuilder(resolvedPath, "--version");
        testPb.redirectErrorStream(true);
        Process testP = testPb.start();
        boolean testDone = testP.waitFor(30, TimeUnit.SECONDS);
        if (!testDone) {
            testP.destroyForcibly();
            throw new IllegalArgumentException(
                "命令 '" + resolvedPath + " --version' 执行超时 (30s)，请检查命令是否正常。");
        }
        String testOutput = new String(testP.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (testP.exitValue() != 0) {
            throw new IllegalArgumentException(
                "命令 '" + baseCmd + "' 无法正常执行:\n" + testOutput);
        }
        log.info("  命令版本: " + testOutput);
        return resolvedPath;
    }

    /** 构建连接失败的详细诊断信息。 */
    private String buildFailureDetail(McpServerConfig cfg, Exception e) {
        StringBuilder sb = new StringBuilder();
        sb.append("MCP Server 连接失败\n\n");
        sb.append("Server 名称: ").append(cfg.getName()).append("\n");
        sb.append("传输方式: ").append(cfg.getTransport()).append("\n");

        if (cfg.getTransport() == McpServerConfig.TransportType.STDIO) {
            sb.append("命令: ").append(cfg.getCommand()).append("\n\n");
            String baseCmd = parseCommand(cfg.getCommand())[0];

            if (isTimeout(e)) {
                sb.append("原因: 初始化超时 (等待 ").append(INIT_TIMEOUT_SECONDS).append(" 秒)\n\n");
                sb.append("排查建议:\n");
                sb.append("1. 在终端手动运行一次该命令，检查是否正常:\n");
                sb.append("   ").append(cfg.getCommand()).append("\n");
                sb.append("2. 确认网络连接正常\n");
                sb.append("3. 手动运行成功后重新测试连接\n");
            } else if (isCommandNotFound(e)) {
                sb.append("原因: 命令不可用\n\n");
                sb.append("排查建议:\n");
                sb.append("1. 确认 ").append(baseCmd).append(" 已安装\n");
                sb.append("2. 打开终端输入: ").append(baseCmd).append(" --version\n");
            } else {
                sb.append("异常类型: ").append(e.getClass().getName()).append("\n");
                sb.append("异常消息: ").append(e.getMessage() != null ? e.getMessage() : "(无)").append("\n\n");
                sb.append("排查建议:\n");
                sb.append("1. 在终端手动运行: ").append(cfg.getCommand()).append("\n");
                sb.append("2. 检查命令输出中的错误信息\n");
                sb.append("3. 确认 MCP Server 包名和版本正确\n");
            }
        } else {
            sb.append("URL: ").append(cfg.getUrl()).append("\n\n");
            sb.append("排查建议:\n");
            sb.append("1. 确认 URL 可访问\n");
            sb.append("2. 确认 MCP Server 已启动并监听该 URL\n");
            sb.append("3. 检查防火墙/代理设置\n");
        }

        sb.append("\n完整堆栈:\n");
        sb.append(stackTraceToString(e));
        return sb.toString();
    }

    private boolean isTimeout(Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof java.util.concurrent.TimeoutException) return true;
            cause = cause.getCause();
        }
        return false;
    }

    private boolean isCommandNotFound(Throwable e) {
        if (e instanceof IllegalArgumentException) return true;
        Throwable cause = e.getCause();
        while (cause != null) {
            if (cause instanceof java.io.IOException &&
                cause.getMessage() != null &&
                (cause.getMessage().contains("Cannot run program") ||
                 cause.getMessage().contains("No such file") ||
                 cause.getMessage().contains("CreateProcess"))) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private boolean isWindowsWin() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static String stackTraceToString(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        java.io.PrintWriter pw = new java.io.PrintWriter(sw);
        t.printStackTrace(pw);
        return sw.toString();
    }

    /** 将命令字符串按空格拆分，支持简单引号。 */
    private String[] parseCommand(String command) {
        if (command == null || command.trim().isEmpty()) {
            return new String[]{""};
        }
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (char c : command.trim().toCharArray()) {
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == ' ' && !inQuotes) {
                if (current.length() > 0) {
                    parts.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            parts.add(current.toString());
        }
        return parts.toArray(new String[0]);
    }
}
