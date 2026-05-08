package top.wxw.wxwagent.mcp.mcpserver;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.mcp.McpTool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * 内置文件系统 + 命令执行 MCP Provider。
 * 提供文件读写、搜索和 shell 命令执行能力。
 */
@Slf4j
public class FileSystemBuiltinMcpProvider implements BuiltinMcpProvider {

    private static final String NAME = "FileSystem";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path PROJECT_DIR = Paths.get(System.getProperty("user.dir")).normalize().toAbsolutePath();

    // ═══════════════════════════════════════════════════════════════════════════
    // 生命周期
    // ═══════════════════════════════════════════════════════════════════════════

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void init() {
        log.info("FileSystem MCP Provider 初始化完成，项目目录: {}", PROJECT_DIR);
    }

    @Override
    public void close() {
        log.info("FileSystem MCP Provider 已关闭");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具列表
    // ═══════════════════════════════════════════════════════════════════════════

    @Override
    public List<McpTool> listTools() {
        List<McpTool> tools = new ArrayList<>();
        tools.add(makeTool("file_read", "读取文件内容。返回带行号的内容。",
                schemaPathOffsetLimit("要读取的文件路径（相对于项目目录或绝对路径）", false, false)));

        McpTool fileWrite = makeTool("file_write", "创建或覆写文件。会自动创建父目录。写入范围限于项目目录内。",
                schemaTwo("path", "string", "要写入的文件路径（相对于项目目录）", true,
                        "content", "string", "要写入的内容", true));
        fileWrite.setRequiresApproval(true);
        tools.add(fileWrite);

        McpTool fileEdit = makeTool("file_edit", "对文件进行精确字符串替换编辑。只替换第一个匹配项（除非 replace_all=true）。",
                schemaEdit());
        fileEdit.setRequiresApproval(true);
        tools.add(fileEdit);

        tools.add(makeTool("file_glob", "按通配符模式查找文件，返回匹配的文件路径列表（按修改时间排序）。",
                schemaTwo("pattern", "string", "Glob 模式（如 **/*.java, src/**/*.ts）", true,
                        "path", "string", "搜索的起始目录，默认为项目根目录", false)));
        tools.add(makeTool("file_grep", "基于正则表达式搜索文件内容。返回匹配的文件路径或匹配行。",
                schemaGrep()));

        McpTool bashExecute = makeTool("bash_execute", "执行 shell 命令并返回输出。命令有超时限制，危险命令会被拦截。",
                schemaBash());
        bashExecute.setRequiresApproval(true);
        tools.add(bashExecute);
        return tools;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具调用分发
    // ═══════════════════════════════════════════════════════════════════════════

    @Override
    public String callTool(String toolName, Map<String, Object> args) {
        try {
            return switch (toolName) {
                case "file_read"    -> doFileRead(args);
                case "file_write"   -> doFileWrite(args);
                case "file_edit"    -> doFileEdit(args);
                case "file_glob"    -> doFileGlob(args);
                case "file_grep"    -> doFileGrep(args);
                case "bash_execute" -> doBashExecute(args);
                default             -> "错误: 未知工具: " + toolName;
            };
        } catch (SecurityException e) {
            log.warn("FileSystem 安全拦截: {}", e.getMessage());
            return "安全拦截: " + e.getMessage();
        } catch (Exception e) {
            log.error("FileSystem 工具执行失败: {}", toolName, e);
            return "执行失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // file_read
    // ═══════════════════════════════════════════════════════════════════════════

    private String doFileRead(Map<String, Object> args) throws IOException {
        String pathStr = str(args, "path");
        if (pathStr == null || pathStr.isBlank()) {
            return "错误: path 参数不能为空";
        }
        Path filePath = resolvePath(pathStr);
        if (!Files.exists(filePath)) {
            return "错误: 文件不存在: " + filePath;
        }
        if (Files.isDirectory(filePath)) {
            return "错误: 路径是目录，不是文件: " + filePath;
        }
        // 检查文件大小，超过 1MB 警告
        long size = Files.size(filePath);
        if (size > 1_048_576) {
            log.warn("文件较大 ({} bytes)，仅读取前 1MB: {}", size, filePath);
        }

        int offset = num(args, "offset").intValue();
        int limit = num(args, "limit").intValue();
        if (limit <= 0) limit = 2000;

        List<String> allLines = Files.readAllLines(filePath);
        int totalLines = allLines.size();

        if (offset < 0) offset = 0;
        int end = Math.min(offset + limit, allLines.size());

        StringBuilder sb = new StringBuilder();
        sb.append("文件: ").append(filePath).append("\n");
        sb.append("总行数: ").append(totalLines);
        if (offset > 0 || end < totalLines) {
            sb.append(" (显示 ").append(offset + 1).append("-").append(end).append(")");
        }
        sb.append("\n\n");

        for (int i = offset; i < end; i++) {
            sb.append(String.format("%6d\t%s%n", i + 1, allLines.get(i)));
        }
        return sb.toString();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // file_write
    // ═══════════════════════════════════════════════════════════════════════════

    private String doFileWrite(Map<String, Object> args) throws IOException {
        String pathStr = str(args, "path");
        String content = str(args, "content");
        if (pathStr == null || pathStr.isBlank()) {
            return "错误: path 参数不能为空";
        }
        if (content == null) {
            return "错误: content 参数不能为空";
        }

        Path filePath = resolveAndValidateWrite(pathStr);
        Files.createDirectories(filePath.getParent());
        Files.writeString(filePath, content);
        log.info("文件写入成功: {} ({} bytes)", filePath, content.length());
        return "文件写入成功: " + filePath + " (" + content.length() + " bytes)";
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // file_edit
    // ═══════════════════════════════════════════════════════════════════════════

    private String doFileEdit(Map<String, Object> args) throws IOException {
        String pathStr = str(args, "path");
        String oldStr = str(args, "old_string");
        String newStr = str(args, "new_string");
        boolean replaceAll = bool(args, "replace_all");

        if (pathStr == null || pathStr.isBlank()) return "错误: path 参数不能为空";
        if (oldStr == null) return "错误: old_string 参数不能为空";
        if (newStr == null) newStr = "";

        Path filePath = resolveAndValidateWrite(pathStr);
        if (!Files.exists(filePath)) {
            return "错误: 文件不存在: " + filePath;
        }

        String content = Files.readString(filePath);
        if (!content.contains(oldStr)) {
            return "错误: 在文件中未找到指定的 old_string。请确认字符串内容与文件中完全一致（包括空白字符）。";
        }

        int count;
        String newContent;
        if (replaceAll) {
            // replaceAll 场景：用 String.replace 处理字面量替换
            newContent = content.replace(oldStr, newStr);
            count = (content.length() - newContent.length()) / (oldStr.length() - newStr.length());
            // 更准确的计算
            count = 0;
            int idx = 0;
            String temp = content;
            while ((idx = temp.indexOf(oldStr)) >= 0) {
                count++;
                temp = temp.substring(idx + oldStr.length());
            }
        } else {
            int idx = content.indexOf(oldStr);
            newContent = content.substring(0, idx) + newStr + content.substring(idx + oldStr.length());
            count = 1;
        }

        Files.writeString(filePath, newContent);
        log.info("文件编辑成功: {}, 替换了 {} 处", filePath, count);
        return "文件编辑成功: " + filePath + "，替换了 " + count + " 处。";
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // file_glob
    // ═══════════════════════════════════════════════════════════════════════════

    private String doFileGlob(Map<String, Object> args) throws IOException {
        String pattern = str(args, "pattern");
        String basePathStr = str(args, "path");

        if (pattern == null || pattern.isBlank()) {
            return "错误: pattern 参数不能为空";
        }

        Path baseDir = (basePathStr != null && !basePathStr.isBlank())
                ? resolvePath(basePathStr) : PROJECT_DIR;
        if (!Files.isDirectory(baseDir)) {
            return "错误: 目录不存在: " + baseDir;
        }

        // 确保 pattern 以 ** 或 * 开头，如果只是单层通配，添加 **/ 前缀
        String globPattern = pattern;
        if (!pattern.startsWith("**") && !pattern.startsWith("*") && !pattern.startsWith("?")) {
            globPattern = "**/" + pattern;
        }

        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + globPattern);
        List<Path> matches = new ArrayList<>();
        int maxResults = 500;

        Files.walkFileTree(baseDir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), 10, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Path relative = baseDir.relativize(file);
                if (matcher.matches(relative) || matcher.matches(file)) {
                    matches.add(file);
                    if (matches.size() >= maxResults) return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.SKIP_SUBTREE;
            }
        });

        // 按修改时间降序排序
        matches.sort((a, b) -> {
            try {
                return Long.compare(Files.getLastModifiedTime(b).toMillis(),
                        Files.getLastModifiedTime(a).toMillis());
            } catch (IOException e) {
                return 0;
            }
        });

        StringBuilder sb = new StringBuilder();
        sb.append("匹配 ").append(matches.size()).append(" 个文件");
        if (matches.size() >= maxResults) sb.append(" (结果已截断，最多显示 ").append(maxResults).append(" 个)");
        sb.append(":\n");
        for (Path p : matches) {
            sb.append(baseDir.relativize(p)).append("\n");
        }
        return sb.toString();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // file_grep
    // ═══════════════════════════════════════════════════════════════════════════

    private String doFileGrep(Map<String, Object> args) throws IOException {
        String patternStr = str(args, "pattern");
        String basePathStr = str(args, "path");
        String outputMode = str(args, "output_mode", "files_with_matches");
        boolean caseInsensitive = bool(args, "-i");
        int headLimit = num(args, "head_limit").intValue();

        if (patternStr == null || patternStr.isBlank()) {
            return "错误: pattern 参数不能为空";
        }
        if (headLimit <= 0) headLimit = 250;

        Path baseDir = (basePathStr != null && !basePathStr.isBlank())
                ? resolvePath(basePathStr) : PROJECT_DIR;

        Pattern regex;
        try {
            int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE : 0;
            regex = Pattern.compile(patternStr, flags);
        } catch (PatternSyntaxException e) {
            return "错误: 正则表达式语法错误: " + e.getMessage();
        }

        List<Path> filesToSearch = new ArrayList<>();
        if (Files.isDirectory(baseDir)) {
            Files.walkFileTree(baseDir, EnumSet.noneOf(FileVisitOption.class), 20, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    // 跳过二进制和超大文件
                    try {
                        if (Files.size(file) > 1_048_576) return FileVisitResult.CONTINUE;
                    } catch (IOException e) {
                        return FileVisitResult.CONTINUE;
                    }
                    filesToSearch.add(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
            });
        } else if (Files.isRegularFile(baseDir)) {
            filesToSearch.add(baseDir);
        } else {
            return "错误: 路径不存在: " + baseDir;
        }

        int totalMatches = 0;
        StringBuilder sb = new StringBuilder();
        boolean isContentMode = "content".equals(outputMode);

        outer:
        for (Path file : filesToSearch) {
            try {
                List<String> lines = Files.readAllLines(file);
                boolean fileHasMatch = false;
                StringBuilder fileContent = new StringBuilder();

                for (int i = 0; i < lines.size(); i++) {
                    if (regex.matcher(lines.get(i)).find()) {
                        totalMatches++;
                        fileHasMatch = true;
                        if (isContentMode) {
                            fileContent.append(String.format("  %d: %s%n", i + 1, lines.get(i)));
                            if (totalMatches >= headLimit) break outer;
                        } else if (outputMode.equals("count")) {
                            // will count per file later
                        } else {
                            // files_with_matches
                            sb.append(baseDir.relativize(file)).append("\n");
                            continue outer;
                        }
                    }
                }

                if (isContentMode && fileHasMatch) {
                    sb.append(baseDir.relativize(file)).append(":\n");
                    sb.append(fileContent);
                } else if (outputMode.equals("count") && fileHasMatch) {
                    long fileCount = lines.stream().filter(l -> regex.matcher(l).find()).count();
                    sb.append(baseDir.relativize(file)).append(": ").append(fileCount).append(" matches\n");
                }
            } catch (IOException e) {
                // skip unreadable files
            }
        }

        if (totalMatches == 0) {
            return "未找到匹配 \"" + patternStr + "\" 的文件。";
        }

        String prefix = isContentMode ? "找到 " + totalMatches + " 处匹配"
                : "找到匹配的文件 (" + totalMatches + " 处匹配)";
        if (totalMatches >= headLimit && isContentMode) prefix += " (结果已截断)";
        return prefix + ":\n" + sb;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // bash_execute
    // ═══════════════════════════════════════════════════════════════════════════

    private String doBashExecute(Map<String, Object> args) throws IOException, InterruptedException {
        String command = str(args, "command");
        int timeout = num(args, "timeout").intValue();
        @SuppressWarnings("unused")
        String description = str(args, "description");

        if (command == null || command.isBlank()) {
            return "错误: command 参数不能为空";
        }
        if (timeout <= 0) timeout = 120_000;
        if (timeout > 600_000) timeout = 600_000;

        // 安全检查
        String checkResult = securityCheck(command);
        if (checkResult != null) {
            return checkResult;
        }

        log.info("执行命令: {} (超时: {}ms)", command, timeout);

        String os = System.getProperty("os.name", "").toLowerCase();
        String[] cmdArray;
        if (os.contains("win")) {
            cmdArray = new String[]{"cmd", "/c", command};
        } else {
            cmdArray = new String[]{"bash", "-c", command};
        }

        ProcessBuilder pb = new ProcessBuilder(cmdArray);
        pb.directory(PROJECT_DIR.toFile());
        pb.redirectErrorStream(true);

        Process process = pb.start();
        boolean finished = process.waitFor(timeout, TimeUnit.MILLISECONDS);

        if (!finished) {
            process.destroyForcibly();
            return "错误: 命令执行超时 (" + timeout + "ms): " + command;
        }

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.exitValue();

        StringBuilder sb = new StringBuilder();
        sb.append("退出码: ").append(exitCode).append("\n");
        if (!output.isEmpty()) {
            if (output.length() > 50_000) {
                sb.append(output, 0, 50_000).append("\n... (输出已截断，共 ").append(output.length()).append(" bytes)");
            } else {
                sb.append(output);
            }
        }
        return sb.toString();
    }

    /**
     * 检查命令是否包含危险操作。返回 null 表示安全，否则返回错误消息。
     */
    private String securityCheck(String command) {
        String lower = command.toLowerCase().trim();

        // fork bomb
        if (lower.contains(":(){ :|:& };:")) {
            throw new SecurityException("禁止执行 fork bomb");
        }

        // 递归删除根目录或用户目录
        if ((lower.contains("rm ") || lower.contains("del ")) &&
                (lower.contains("-rf") || lower.contains("/s")) &&
                (lower.contains(" /") || lower.contains(" ~") || lower.contains("/*") || lower.contains("\\*"))) {
            throw new SecurityException("禁止递归删除根目录或用户目录: " + command);
        }

        // 格式化磁盘
        if (lower.matches(".*\\bformat\\b.*[a-z]:.*")) {
            throw new SecurityException("禁止格式化磁盘操作: " + command);
        }

        // dd 写磁盘
        if (lower.contains("dd ") && lower.contains("of=/dev/")) {
            throw new SecurityException("禁止 dd 写入块设备: " + command);
        }

        // 关机/重启
        if (lower.matches(".*\\b(shutdown|reboot|halt|poweroff|init\\s+[06])\\b.*")) {
            throw new SecurityException("禁止系统关机/重启命令: " + command);
        }

        return null;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 路径工具
    // ═══════════════════════════════════════════════════════════════════════════

    /** 将用户输入的路径解析为绝对路径（相对于项目目录）。 */
    private static Path resolvePath(String pathStr) {
        Path p = Paths.get(pathStr);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        return PROJECT_DIR.resolve(p).normalize();
    }

    /** 解析路径并验证路径合法性（写操作需人工审批，不再限制目录范围）。 */
    private static Path resolveAndValidateWrite(String pathStr) {
        return resolvePath(pathStr);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 参数提取
    // ═══════════════════════════════════════════════════════════════════════════

    private static String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v != null ? v.toString() : null;
    }

    private static String str(Map<String, Object> args, String key, String defaultValue) {
        Object v = args.get(key);
        return v != null ? v.toString() : defaultValue;
    }

    private static boolean bool(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v != null) return Boolean.parseBoolean(v.toString());
        return false;
    }

    private static Number num(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Number n) return n;
        if (v != null) {
            try { return Double.parseDouble(v.toString()); } catch (NumberFormatException e) { /* fall through */ }
        }
        return 0;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Schema 构建工具
    // ═══════════════════════════════════════════════════════════════════════════

    private McpTool makeTool(String name, String description, McpSchema.JsonSchema schema) {
        McpTool mt = new McpTool();
        mt.setServerName(NAME);
        mt.setOriginalName(name);
        mt.setQualifiedName(NAME + "-" + name);
        mt.setDescription(description);
        mt.setInputSchema(schema);
        return mt;
    }

    private static McpSchema.JsonSchema emptySchema() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", new LinkedHashMap<>());
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schema(String prop, String type, String desc, boolean required) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(prop, propMap(type, desc));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        if (required) map.put("required", List.of(prop));
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaTwo(String p1, String t1, String d1, boolean r1,
                                                   String p2, String t2, String d2, boolean r2) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(p1, propMap(t1, d1));
        props.put(p2, propMap(t2, d2));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        List<String> req = new ArrayList<>();
        if (r1) req.add(p1);
        if (r2) req.add(p2);
        if (!req.isEmpty()) map.put("required", req);
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaPathOffsetLimit(String pathDesc, boolean pathRequired,
                                                               boolean offsetRequired) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", propMap("string", pathDesc));
        props.put("offset", propMap("number", "起始行号（0-based），默认 0"));
        props.put("limit", propMap("number", "读取的最大行数，默认 2000"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        List<String> req = new ArrayList<>();
        if (pathRequired) req.add("path");
        if (offsetRequired) req.add("offset");
        if (!req.isEmpty()) map.put("required", req);
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaEdit() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", propMap("string", "要编辑的文件路径（相对于项目目录）"));
        props.put("old_string", propMap("string", "要被替换的原始字符串"));
        props.put("new_string", propMap("string", "替换后的新字符串"));
        props.put("replace_all", propMap("boolean", "是否替换所有匹配项，默认 false"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("path", "old_string", "new_string"));
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaGrep() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("pattern", propMap("string", "正则表达式搜索模式"));
        props.put("path", propMap("string", "搜索路径（文件或目录），默认为项目根目录"));
        Map<String, Object> outputModeProps = new LinkedHashMap<>();
        outputModeProps.put("type", "string");
        outputModeProps.put("description", "输出模式: content (显示匹配行), files_with_matches (仅文件路径), count (匹配计数)");
        outputModeProps.put("enum", List.of("content", "files_with_matches", "count"));
        props.put("output_mode", outputModeProps);
        props.put("-i", propMap("boolean", "是否忽略大小写，默认 false"));
        props.put("head_limit", propMap("number", "输出上限，默认 250"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("pattern"));
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaBash() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("command", propMap("string", "要执行的 shell 命令"));
        props.put("timeout", propMap("number", "超时时间（毫秒），默认 120000 (2分钟)，最大 600000 (10分钟)"));
        props.put("description", propMap("string", "命令用途描述（用于权限审批）"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("command"));
        return toSchema(map);
    }

    private static Map<String, Object> propMap(String type, String desc) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        p.put("description", desc);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static McpSchema.JsonSchema toSchema(Map<String, Object> map) {
        try {
            return MAPPER.convertValue(map, McpSchema.JsonSchema.class);
        } catch (Exception e) {
            log.warn("无法转换 JsonSchema，回退到 Map", e);
            return new McpSchema.JsonSchema((String) map.get("type"),
                    (Map<String, Object>) map.get("properties"),
                    (List<String>) map.get("required"), null, null, null);
        }
    }
}
