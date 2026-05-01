package com.wxwagent.config;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个模型配置实体，包含名称、协议类型、模型名、API Key 和 Base URL。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ModelConfig {
    private String name = "";
    private Protocol protocol = Protocol.OPENAI;
    private String model = "";
    private String apiKey = "";
    private String baseUrl = "";

    /** 检查当前配置是否填写完整。 */
    public boolean isValid() {
        return name != null && !name.isEmpty()
                && protocol != null
                && model != null && !model.isEmpty()
                && apiKey != null && !apiKey.isEmpty()
                && baseUrl != null && !baseUrl.isEmpty();
    }

    /** 创建当前配置的深拷贝。 */
    public ModelConfig copy() {
        return new ModelConfig(name, protocol, model, apiKey, baseUrl);
    }
}
