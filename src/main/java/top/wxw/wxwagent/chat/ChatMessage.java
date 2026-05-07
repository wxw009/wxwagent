package top.wxw.wxwagent.chat;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 通用聊天消息，用于 Agent 与大模型 API 交互。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChatMessage {
    private String role;
    private String content;
    private String reasoningContent;
    private List<String> imagePaths;

    public ChatMessage(String role, String content) {
        this.role = role;
        this.content = content;
        this.reasoningContent = null;
        this.imagePaths = new ArrayList<>();
    }
}
