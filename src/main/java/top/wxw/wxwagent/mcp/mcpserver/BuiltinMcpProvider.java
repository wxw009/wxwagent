package top.wxw.wxwagent.mcp.mcpserver;

import top.wxw.wxwagent.mcp.McpTool;

import java.util.List;
import java.util.Map;

/**
 * 内置 MCP Provider 接口，用于在 JVM 内部直接提供 MCP 工具能力。
 */
public interface BuiltinMcpProvider {

    String getName();

    List<McpTool> listTools();

    String callTool(String toolName, Map<String, Object> args);

    void init();

    void close();
}