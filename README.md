# wxwAgent

一个交互式 AI Agent CLI 工具，灵感来源于 Claude Code。

## 特性

- 交互式 REPL 界面
- 自然语言任务处理
- 文件系统操作
- 代码生成与修改

## 快速开始

```bash
# 构建
go build -o wxwagent ./cmd/wxwagent

# 运行
./wxwagent
```

## 使用

启动后进入交互模式：

```
wxwAgent> 帮我写一个 hello world 程序
```

内置命令：
- `/help` - 显示帮助
- `/exit` - 退出

## 配置

通过环境变量配置：

| 变量名 | 说明 | 默认值 |
|--------|------|--------|
| WXW_MODEL | 使用的模型 | default |
| WXW_API_KEY | API 密钥 | - |
| WXW_BASE_URL | API 基础地址 | - |
| WXW_WORKSPACE | 工作目录 | . |
