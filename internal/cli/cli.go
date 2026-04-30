package cli

import (
	"bufio"
	"fmt"
	"os"
	"strings"

	"gitee.com/wxw999000/wxwAgent/internal/agent"
	"gitee.com/wxw999000/wxwAgent/internal/config"
	"github.com/spf13/cobra"
)

func init() {
	cobra.MousetrapHelpText = ""
}

var rootCmd = &cobra.Command{
	Use:   "wxwagent",
	Short: "wxwAgent - 一个交互式 AI Agent CLI 工具",
	Long: `wxwAgent 是一个命令行交互式 Agent 工具，
你可以通过自然语言与 Agent 对话，完成代码编写、文件操作、任务执行等任务。`,
	RunE: runInteractive,
}

func Execute() error {
	return rootCmd.Execute()
}

func runInteractive(cmd *cobra.Command, args []string) error {
	fmt.Println("欢迎使用 wxwAgent!")
	fmt.Println("输入你的需求，或输入 /help 查看可用命令，/exit 退出。")
	fmt.Println()

	ag := agent.New()
	reader := bufio.NewReader(os.Stdin)

	for {
		fmt.Print("wxwAgent> ")
		input, err := reader.ReadString('\n')
		if err != nil {
			return err
		}

		input = strings.TrimSpace(input)
		if input == "" {
			continue
		}

		// 处理内置命令
		if strings.HasPrefix(input, "/") {
			if handleBuiltin(input) {
				break
			}
			continue
		}

		// 交给 Agent 处理
		if err := ag.Process(input); err != nil {
			fmt.Fprintf(os.Stderr, "处理失败: %v\n", err)
		}
	}

	fmt.Println("再见!")
	return nil
}

func handleBuiltin(input string) bool {
	parts := strings.Fields(input)
	if len(parts) == 0 {
		return false
	}

	cmd := parts[0]
	switch cmd {
	case "/exit", "/quit":
		return true
	case "/help":
		fmt.Println("可用命令:")
		fmt.Println("  /help              - 显示帮助")
		fmt.Println("  /set <key> <value> - 设置配置项")
		fmt.Println("  /get <key>         - 获取配置项")
		fmt.Println("  /config            - 列出所有配置")
		fmt.Println("  /exit              - 退出程序")
	case "/set":
		if len(parts) != 3 {
			fmt.Println("用法: /set <key> <value>")
			fmt.Println("例如: /set api_key sk-xxx")
			return false
		}
		cfg := config.Load()
		if err := cfg.Set(parts[1], parts[2]); err != nil {
			fmt.Printf("错误: %v\n", err)
			return false
		}
		if err := cfg.Save(); err != nil {
			fmt.Printf("保存失败: %v\n", err)
			return false
		}
		fmt.Printf("已设置 %s\n", parts[1])
	case "/get":
		if len(parts) != 2 {
			fmt.Println("用法: /get <key>")
			return false
		}
		cfg := config.Load()
		val, err := cfg.Get(parts[1])
		if err != nil {
			fmt.Printf("错误: %v\n", err)
			return false
		}
		fmt.Println(val)
	case "/config":
		cfg := config.Load()
		fmt.Printf("%-12s %s\n", "KEY", "VALUE")
		fmt.Println("---------------------------")
		printConfigKV("model", cfg.Model)
		printConfigKV("api_key", mask(cfg.APIKey))
		printConfigKV("base_url", cfg.BaseURL)
		printConfigKV("workspace", cfg.Workspace)
	default:
		fmt.Println("未知命令，输入 /help 查看帮助")
	}
	return false
}

func printConfigKV(key, value string) {
	fmt.Printf("%-12s %s\n", key, value)
}

func mask(s string) string {
	if s == "" {
		return "(empty)"
	}
	if len(s) <= 4 {
		return "****"
	}
	return s[:2] + "****" + s[len(s)-2:]
}
