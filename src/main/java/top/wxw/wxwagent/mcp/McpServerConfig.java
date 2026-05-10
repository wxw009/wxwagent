package top.wxw.wxwagent.mcp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.HashMap;
import java.util.Map;

/**
 * 单个 MCP Server 的配置信息。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonIgnoreProperties(ignoreUnknown = true)
public class McpServerConfig {

    public enum TransportType {
        STDIO, SSE, STREAMABLE
    }

    private String name;
    private TransportType transport;
    private String command;
    private String url;
    @Builder.Default
    private Map<String, String> env = new HashMap<>();
    @Builder.Default
    private boolean enabled = true;
    @Builder.Default
    private boolean builtin = false;
    private String builtinType;
}
