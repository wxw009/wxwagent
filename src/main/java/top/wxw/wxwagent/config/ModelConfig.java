package top.wxw.wxwagent.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个模型配置实体，包含名称、协议类型、模型名、API Key 和 Base URL。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ModelConfig {
    private String name = "";
    private Protocol protocol = Protocol.OPENAI;
    private String model = "";
    private String apiKey = "";
    private String baseUrl = "";
    private boolean stream = true;

    /** 检查当前配置是否填写完整。 */
    @JsonIgnore
    public boolean isValid() {
        return name != null && !name.isEmpty()
                && protocol != null
                && model != null && !model.isEmpty()
                && apiKey != null && !apiKey.isEmpty()
                && baseUrl != null && !baseUrl.isEmpty();
    }

    /** 创建当前配置的深拷贝。 */
    public ModelConfig copy() {
        ModelConfig copy = new ModelConfig();
        copy.setName(name);
        copy.setProtocol(protocol);
        copy.setModel(model);
        copy.setApiKey(apiKey);
        copy.setBaseUrl(baseUrl);
        copy.setStream(stream);
        return copy;
    }
}
