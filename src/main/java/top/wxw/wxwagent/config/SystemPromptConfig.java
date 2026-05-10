package top.wxw.wxwagent.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class SystemPromptConfig {
    private String name = "";
    private String prompt = "";
    private boolean builtin = false;

    public SystemPromptConfig(String name, String prompt) {
        this.name = name;
        this.prompt = prompt;
        this.builtin = false;
    }
}
