# wxwagent

## 构建 / 打包

改完代码后直接执行 `build-windows.bat` 打包，不要再问。生成 `dist\wxwagent\wxwagent.exe`（jlink 裁剪 JRE + jpackage app-image，最终用户无需 JDK）。

```bash
# Git Bash 下执行：
cmd //c "D:\java\personal_project\wxwagent\build-windows.bat"
```

## 环境

- JDK 根目录：`D:\java\jdk\`，本项目用 `jdk-21.0.11`（其他版本：jdk-17.0.11、jdk1.8.0_311、graalvm-jdk-21.0.11）
- Maven 根目录：`D:\java\maven\`，本项目用 `apache-maven-3.9.9`（其他版本：3.9.3、3.8.3、3.8.1、3.6.2、3.6.1）
- 命令行 PATH 中没有 `java`/`javac`/`jpackage`/`mvn`，必须用全路径调用
- Maven 调用前需 `export JAVA_HOME=D:\java\jdk\jdk-21.0.11`

## 注意事项

- **绝对不能删除 `.wxwagent` 目录**（含 `dist\wxwagent\.wxwagent`），里面是用户的所有数据：config.json、会话记录、日志、图片。删了数据就没了。
- 构建报 "Failed to preserve user data" 时，只清理 `.dist-preserve` 目录，不要删 `.wxwagent`。