# wxwagent

一个交互式 AI Agent GUI 工具，灵感来源于 Claude Code。

## 特性

- 交互式 GUI 界面（Swing）
- 支持多模型配置管理（OpenAI / Anthropic 协议）
- SSE 流式输出，实时逐字显示 AI 回复
- 自动根据首次对话内容生成会话标题
- 配置连通性检测
- 会话自动保存与历史管理（发送第一条消息后自动存盘）
- Markdown 渲染（代码块、列表、表格等）
- 发送时可随时中止请求
- 内置 JDK 21，免环境运行

## 快速开始

### 免环境运行（已内置 JDK）

项目已内置 JDK 21，首次使用前需将对应平台的 JDK 压缩包解压到 `env/jdk-21.0.11`。

- **Windows**：双击 `wxwagent.bat` 运行
- **Linux / macOS**：执行 `./wxwagent.sh`

### 自行编译

```bash
# 构建
mvn package

# 运行
java -jar target/wxwagent-1.0.0.jar
```

## 使用

启动后进入图形界面：

1. 先在菜单 **配置 -> 模型配置** 中添加并设置大模型 API 信息
2. 在菜单 **模型** 中切换当前使用的模型配置
3. 在底部输入框输入需求，按回车或点击发送开始对话
4. Agent 回复会以 SSE 流式方式逐字显示，可随时点击 **中止** 停止生成
5. 首次对话完成后，系统会自动为大模型生成会话标题
6. 左侧会话列表倒序展示，点击可切换历史会话；新会话在发送第一条消息后才会自动存盘

## 数据目录

客户收到的是一个独立的 `wxwagent/` 文件夹，解压后双击运行即可：

```
wxwagent/
├── wxwagent.bat
├── wxwagent.sh
├── env/
│   ├── jdk-21.0.11/
│   └── wxwagent.jar
└── .wxwagent/          <- 运行时自动生成
    ├── config.json
    └── sessions/
```

## 配置

配置文件存储在 `.wxwagent/config.json`，支持通过 GUI 的 **模型配置** 对话框管理。

### 模型配置字段

| 字段 | 说明 | 示例 |
|------|------|------|
| name | 配置名称 | GPT-4 |
| protocol | API 协议 | `openai` 或 `anthropic` |
| model | 模型名称 | gpt-4o |
| apiKey | API 密钥 | sk-xxx |
| baseUrl | API 根地址 | `https://api.openai.com` |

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

### 工作区

| 配置项 | 说明 | 默认值 |
|--------|------|--------|
| workspace | 工作目录 | `.` |
