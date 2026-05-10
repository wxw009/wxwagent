package top.wxw.wxwagent.agent;

/**
 * 流式工具调用累积器，用于在 SSE 流中逐块累积工具调用参数。
 */
class ToolCallAccum {
    String id = "";
    String type = "function";
    String name = "";
    final StringBuilder args = new StringBuilder();
}
