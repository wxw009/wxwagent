package top.wxw.wxwagent.model;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/** 单条聊天消息。 */
@Getter
@Setter
public class Message {
    private final MessageRole role;
    private String content;
    private String reasoningContent;
    private final String time;
    private List<String> imagePaths;
    private List<ToolCallInfo> toolCalls;
    private boolean sendToLlm = true;

    public Message(MessageRole role, String content, String time) {
        this.role = role;
        this.content = content;
        this.time = time;
        this.imagePaths = new ArrayList<>();
        this.toolCalls = new ArrayList<>();
    }

    public Message(MessageRole role, String content, String time, List<String> imagePaths) {
        this.role = role;
        this.content = content;
        this.time = time;
        this.imagePaths = imagePaths != null ? imagePaths : new ArrayList<>();
        this.toolCalls = new ArrayList<>();
    }
}
