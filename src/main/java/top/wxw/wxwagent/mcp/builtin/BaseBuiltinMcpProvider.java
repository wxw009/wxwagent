package top.wxw.wxwagent.mcp.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.mcp.McpTool;
import top.wxw.wxwagent.util.JsonUtils;

import java.util.*;

@Slf4j
public abstract class BaseBuiltinMcpProvider implements BuiltinMcpProvider {

    protected static final ObjectMapper MAPPER = JsonUtils.MAPPER;

    protected McpTool makeTool(String name, String description, McpSchema.JsonSchema schema) {
        McpTool mt = new McpTool();
        mt.setServerName(getName());
        mt.setOriginalName(name);
        mt.setQualifiedName(getName() + "-" + name);
        mt.setDescription(description);
        mt.setInputSchema(schema);
        return mt;
    }

    protected static McpSchema.JsonSchema emptySchema() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", new LinkedHashMap<>());
        return toSchema(map);
    }

    protected static McpSchema.JsonSchema schema(String prop, String type, String desc, boolean required) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(prop, propMap(type, desc));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        if (required) map.put("required", List.of(prop));
        return toSchema(map);
    }

    protected static McpSchema.JsonSchema schemaTwo(String p1, String t1, String d1, boolean r1,
                                                     String p2, String t2, String d2, boolean r2) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(p1, propMap(t1, d1));
        props.put(p2, propMap(t2, d2));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        List<String> req = new ArrayList<>();
        if (r1) req.add(p1);
        if (r2) req.add(p2);
        if (!req.isEmpty()) map.put("required", req);
        return toSchema(map);
    }

    protected static Map<String, Object> propMap(String type, String desc) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        p.put("description", desc);
        return p;
    }

    @SuppressWarnings("unchecked")
    protected static McpSchema.JsonSchema toSchema(Map<String, Object> map) {
        try {
            return MAPPER.convertValue(map, McpSchema.JsonSchema.class);
        } catch (Exception e) {
            log.warn("无法转换 JsonSchema，回退到 Map", e);
            return new McpSchema.JsonSchema((String) map.get("type"),
                    (Map<String, Object>) map.get("properties"),
                    (List<String>) map.get("required"), null, null, null);
        }
    }

    /**
     * SchemaBuilder — 用于构建带可选扩展字段的 schema。
     */
    protected static class SchemaBuilder {
        final Map<String, Object> props;
        final List<String> required;
        final Map<String, Object> extras = new LinkedHashMap<>();

        protected SchemaBuilder(Map<String, Object> props, List<String> required) {
            this.props = props;
            this.required = required;
        }

        protected SchemaBuilder withExtra(String name, String type, String desc, boolean req) {
            extras.put(name, propMap(type, desc));
            if (req) required.add(name);
            return this;
        }

        protected McpSchema.JsonSchema build() {
            Map<String, Object> allProps = new LinkedHashMap<>(props);
            allProps.putAll(extras);
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", "object");
            map.put("properties", allProps);
            if (!required.isEmpty()) map.put("required", required);
            return toSchema(map);
        }
    }
}
