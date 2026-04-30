package main

import (
	"fmt"
	"os"

	"gitee.com/wxw999000/wxwAgent/internal/cli"
)

func main() {
	if err := cli.Execute(); err != nil {
		fmt.Fprintf(os.Stderr, "Error: %v\n", err)
		os.Exit(1)
	}
}
