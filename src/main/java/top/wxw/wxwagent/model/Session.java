package top.wxw.wxwagent.model;

import lombok.Getter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 会话实体，包含名称、消息列表和持久化信息。 */
@Getter
public class Session {
    private String name;
    private final List<Message> messages;
    private String fileId;
    private String createdAt;
    private String systemPrompt; // 选用的系统提示词内容，null=无

    public Session(String name) {
        this.name = name;
        this.messages = new ArrayList<>();
        this.fileId = null;
        this.createdAt = LocalDateTime.now().toString();
    }

    public Session(String name, String fileId, String createdAt) {
        this.name = name;
        this.messages = new ArrayList<>();
        this.fileId = fileId;
        this.createdAt = createdAt;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void addMessage(Message msg) {
        messages.add(msg);
    }

    public void setFileId(String fileId) {
        this.fileId = fileId;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }
}
