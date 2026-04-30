package config

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
)

type Config struct {
	Model     string `json:"model"`
	APIKey    string `json:"api_key"`
	BaseURL   string `json:"base_url"`
	Workspace string `json:"workspace"`
}

func configDir() string {
	home, err := os.UserHomeDir()
	if err != nil {
		home = "."
	}
	return filepath.Join(home, ".wxwagent")
}

func configFile() string {
	return filepath.Join(configDir(), "config.json")
}

func EnsureDir() error {
	dir := configDir()
	return os.MkdirAll(dir, 0755)
}

func Load() *Config {
	cfg := &Config{
		Model:     "default",
		APIKey:    "",
		BaseURL:   "",
		Workspace: ".",
	}

	if data, err := os.ReadFile(configFile()); err == nil {
		_ = json.Unmarshal(data, cfg)
	}

	return cfg
}

func (c *Config) Save() error {
	if err := EnsureDir(); err != nil {
		return err
	}
	data, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(configFile(), data, 0644)
}

func KeyToField(key string) (string, bool) {
	switch key {
	case "model":
		return "Model", true
	case "api_key":
		return "APIKey", true
	case "base_url":
		return "BaseURL", true
	case "workspace":
		return "Workspace", true
	default:
		return "", false
	}
}

func (c *Config) Set(key, value string) error {
	switch key {
	case "model":
		c.Model = value
	case "api_key":
		c.APIKey = value
	case "base_url":
		c.BaseURL = value
	case "workspace":
		c.Workspace = value
	default:
		return fmt.Errorf("未知配置项: %s", key)
	}
	return nil
}

func (c *Config) Get(key string) (string, error) {
	switch key {
	case "model":
		return c.Model, nil
	case "api_key":
		return c.APIKey, nil
	case "base_url":
		return c.BaseURL, nil
	case "workspace":
		return c.Workspace, nil
	default:
		return "", fmt.Errorf("未知配置项: %s", key)
	}
}
