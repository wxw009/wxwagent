package top.wxw.wxwagent.mcp.builtin;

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

    // ── 参数提取工具方法 ─────────────────────────────────────────────────

    default String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v != null ? v.toString() : null;
    }

    default String str(Map<String, Object> args, String key, String defaultValue) {
        String v = str(args, key);
        return v != null ? v : defaultValue;
    }

    default boolean bool(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v != null) return Boolean.parseBoolean(v.toString());
        return false;
    }

    default Number num(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Number n) return n;
        if (v != null) {
            try { return Double.parseDouble(v.toString()); } catch (NumberFormatException e) {}
        }
        return null;
    }
}
