package agent

import (
	"context"
	"fmt"
	"time"
)

type Agent struct {
	ctx context.Context
}

func New() *Agent {
	return &Agent{
		ctx: context.Background(),
	}
}

func (a *Agent) Process(input string) error {
	fmt.Printf("[%s] Agent 收到: %s\n", time.Now().Format("15:04:05"), input)
	fmt.Println("  -> 正在处理... (此处接入 LLM 调用逻辑)")
	return nil
}
