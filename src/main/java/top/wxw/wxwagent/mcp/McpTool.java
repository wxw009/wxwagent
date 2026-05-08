package top.wxw.wxwagent.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 聚合后的 MCP Tool 描述，包含来源 Server 信息。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class McpTool {

    /** MCP Server 名称。 */
    private String serverName;

    /** 原始 tool 名称（来自 MCP Server）。 */
    private String originalName;

    /** 全局唯一名称（serverName + "/" + originalName）。 */
    private String qualifiedName;

    /** Tool 描述。 */
    private String description;

    /** 输入参数的 JSON Schema。 */
    private McpSchema.JsonSchema inputSchema;

    /** 是否需要人工审批后才能执行（如写文件、执行命令）。 */
    private boolean requiresApproval = false;
}
