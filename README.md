# wxwagent

一个交互式 AI Agent GUI 工具，支持 MCP（Model Context Protocol）扩展，让 AI 能调用外部工具完成复杂任务。

## 特性

- 交互式 GUI 界面（JavaFX）
- 支持多模型配置管理（OpenAI / Anthropic 协议）
- 多套系统提示词管理，会话级别选择（含内置默认提示词）
- SSE 流式输出，实时逐字显示 AI 回复（支持 stream 开关）
- 推理/思考内容展示（如 DeepSeek/Kimi 的 reasoning_content）
- MCP 支持：连接外部 MCP Server，让 Agent 调用文件系统、浏览器、API 等工具
- 内置 Playwright MCP Provider（浏览器自动化：截图、导航、点击、表单填写等）
- 内置 FileSystem MCP Provider（文件读写、目录浏览）
- Tool Call 可视化：Agent 调用工具的过程及结果实时展示
- 工具调用审批：对敏感操作弹出确认对话框
- 自动根据首次对话内容生成会话标题
- 配置连通性检测（含 MCP Server 连接诊断）
- 会话自动保存与历史管理（发送第一条消息后自动存盘）
- Markdown 渲染（代码块、列表、表格等）
- 发送时可随时中止请求
- 一键打包成 Windows 原生应用（含精简 JRE，客户无需安装 Java）

## 快速开始

### 自行编译

```bash
# 构建
mvn package

# 运行
java -jar target/wxwagent-1.0.0.jar
```

### 打包成 Windows 原生可执行（客户无需 JDK）

项目自带一键打包脚本，使用 JDK 21 自带的 `jlink` + `jpackage`，
生成内置精简 JRE 的 Windows 绿色版应用：

```bat
build-windows.bat
```

需要本机有 JDK 21（或更高），通过环境变量 `JAVA_HOME` 指向 JDK 安装路径
（脚本也会自动尝试默认路径 `D:\java\jdk\jdk-21.0.11`）。

打包产物：`dist\wxwagent\`

```
dist\wxwagent\
├── wxwagent.exe   <- 双击启动，无控制台窗口
├── app\           <- 程序 jar
└── runtime\       <- 精简 JRE（约 50 MB）
```

将整个 `dist\wxwagent\` 目录打包发给客户，解压后双击 `wxwagent.exe` 即可运行，
**无需安装 Java**。

## 使用

启动后进入图形界面：

1. 先在菜单 **管理 -> 模型** 中添加并设置大模型 API 信息
2. 左侧面板顶部下拉框切换当前使用的模型
3. 左侧面板下拉框选择系统提示词（可选，新会话时选定后不可更改）
4. （可选）在菜单 **管理 -> MCP** 中添加外部 MCP Server，扩展 Agent 能力
5. （可选）在菜单 **管理 -> 系统提示词** 中添加自定义提示词模板
6. 在底部输入框输入需求，按回车或点击发送开始对话
7. Agent 回复会以 SSE 流式方式逐字显示，可随时点击 **中止** 停止生成
8. Agent 调用工具时，界面上会实时展示工具名、参数和返回结果
9. 首次对话完成后，系统会自动为大模型生成会话标题
10. 左侧会话列表倒序展示，点击可切换历史会话；新会话在发送第一条消息后才会自动存盘

## MCP（Model Context Protocol）

MCP 让 Agent 能够调用外部工具。程序启动时自动注册两个内置 Provider：

| 内置 Provider | 说明 |
|--------------|------|
| **Playwright** | 浏览器自动化，支持截图、页面导航、元素点击、表单填写、JavaScript 执行等 |
| **FileSystem** | 文件系统操作，支持读写文件、浏览目录 |

你也可以在 **管理 -> MCP** 中添加外部 MCP Server，支持三种传输方式：

| 传输方式 | 适用场景 |
|----------|---------|
| **STDIO** | 本地命令行 MCP Server（如 npx、uvx 启动的进程） |
| **SSE** | 远程 HTTP SSE 端点 |
| **Streamable** | 远程 Streamable HTTP 端点 |

## 数据目录

客户收到的是 `dist\wxwagent\` 目录，解压后双击 `wxwagent.exe` 即可，运行时数据
（配置、历史会话）会自动写入到当前目录下的 `.wxwagent\`：

```
wxwagent\                    <- 发布目录
├── wxwagent.exe
├── app\
├── runtime\
└── .wxwagent\               <- 运行时自动生成
    ├── config.json          <- 模型配置 + MCP Server 配置
    └── sessions\            <- 会话历史
```

## 配置

配置文件存储在 `.wxwagent/config.json`，支持通过 GUI 的 **管理** 菜单下的各对话框管理。

### 模型配置字段

| 字段 | 说明 | 示例 |
|------|------|------|
| name | 配置名称 | GPT-4 |
| protocol | API 协议 | `openai` 或 `anthropic` |
| model | 模型名称 | gpt-4o |
| apiKey | API 密钥 | sk-xxx |
| baseUrl | API 根地址 | `https://api.openai.com` |
| stream | 是否启用流式输出 | `true`（默认） |

### MCP Server 配置字段

| 字段 | 说明 | 示例 |
|------|------|------|
| name | Server 名称 | my-mcp-server |
| transport | 传输方式 | `STDIO` / `SSE` / `STREAMABLE` |
| command | 启动命令（STDIO） | `npx -y @anthropic/mcp-server-filesystem` |
| url | 远程地址（SSE/Streamable） | `http://localhost:8080/sse` |
| enabled | 是否启用 | `true` / `false` |
| env | 环境变量（STDIO） | `{"API_KEY": "xxx"}` |
| builtin | 是否为内置 Provider | `true` / `false` |
| builtinType | 内置 Provider 类型 | `playwright` / `filesystem` |

### 配置示例

**OpenAI（或兼容 OpenAI 的 API，如 Kimi）：**
- 协议：`openai`
- 模型名称：`gpt-4o`
- API Key：`sk-...`
- Base URL：`https://api.openai.com`

**Anthropic：**
- 协议：`anthropic`
- 模型名称：`claude-3-5-sonnet-20241022`
- API Key：`sk-ant-api03-...`
- Base URL：`https://api.anthropic.com`

> 程序会自动在 baseUrl 后拼接 `/v1/chat/completions`（openai）或 `/v1/messages`（anthropic），配置时只需填写根地址即可。

**MCP Server（STDIO 举例）：**
```json
{
  "mcpServers": [
    {
      "name": "filesystem",
      "transport": "STDIO",
      "command": "npx -y @anthropic/mcp-server-filesystem /path/to/allowed/dir",
      "enabled": true,
      "env": {}
    }
  ]
}
```

### 工作区

| 配置项 | 说明 | 默认值 |
|--------|------|--------|
| workspace | 工作目录 | `.` |