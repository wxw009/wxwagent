package top.wxw.wxwagent.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 一次工具调用的记录。 */
@Getter
@AllArgsConstructor
public class ToolCallInfo {
    private final String toolName;
    private final String args;
    private final String result;
    private final boolean isError;
}
