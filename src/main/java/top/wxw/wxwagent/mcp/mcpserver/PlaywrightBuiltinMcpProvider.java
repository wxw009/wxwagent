package top.wxw.wxwagent.mcp.mcpserver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.WaitUntilState;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.mcp.McpTool;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * 内置 Playwright MCP Provider，提供浏览器自动化工具能力。
 */
@Slf4j
public class PlaywrightBuiltinMcpProvider implements BuiltinMcpProvider {

    private static final String NAME = "Playwright";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CHROMIUM_BUILD = "1148";

    private Playwright playwright;
    private Browser browser;
    private BrowserContext context;
    private Page page;
    private String browserPath;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public void init() {
        try {
            Path builtinExec = findBuiltinBrowserExecutable();
            if (builtinExec != null) {
                browserPath = builtinExec.toString();
                log.info("使用内置 Chromium: {}", browserPath);
            } else {
                browserPath = findSystemBrowser();
                if (browserPath == null) {
                    throw new RuntimeException("未找到系统浏览器，也未找到内置 Chromium。请安装 Google Chrome 或 Microsoft Edge。");
                }
                log.info("未找到内置 Chromium，使用系统浏览器: {}", browserPath);
            }
            Playwright.CreateOptions options = new Playwright.CreateOptions();
            Map<String, String> env = new HashMap<>();
            env.put("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1");
            options.setEnv(env);
            playwright = Playwright.create(options);
            log.info("Playwright 初始化完成");
        } catch (Exception e) {
            log.error("Playwright 初始化失败", e);
            throw new RuntimeException("Playwright 初始化失败: " + e.getMessage(), e);
        }
    }

    private Path getAppDir() {
        try {
            String path = PlaywrightBuiltinMcpProvider.class.getProtectionDomain().getCodeSource().getLocation().toURI().getSchemeSpecificPart();
            if (path.startsWith("file:/")) {
                path = path.substring(6);
            }
            if (path.contains("!")) {
                path = path.substring(0, path.indexOf('!'));
            }
            if (path.length() > 2 && path.charAt(0) == '/' && path.charAt(2) == ':') {
                path = path.substring(1);
            }
            Path jarPath = Paths.get(path);
            return jarPath.getParent();
        } catch (Exception e) {
            log.warn("获取应用目录失败", e);
            return Paths.get(System.getProperty("user.dir"));
        }
    }

    private Path findBuiltinBrowserExecutable() {
        Path appDir = getAppDir();
        Path workDir = Paths.get(System.getProperty("user.dir"));

        Path fromApp = tryFindBrowserInDir(appDir);
        if (fromApp != null) {
            return fromApp;
        }

        if (!workDir.equals(appDir)) {
            Path fromWork = tryFindBrowserInDir(workDir);
            if (fromWork != null) {
                return fromWork;
            }
        }
        return null;
    }

    private Path tryFindBrowserInDir(Path baseDir) {
        try {
            Path browsersDir = baseDir.resolve("playwright-browsers");
            Path extractedDir = browsersDir.resolve("chromium-" + CHROMIUM_BUILD);
            Path extractedExec = getChromiumExecutable(extractedDir);
            if (extractedExec != null) {
                return extractedExec;
            }

            Path zipFile = findBrowserZip(browsersDir);
            if (zipFile != null) {
                Path chromiumDir = browsersDir.resolve("chromium-" + CHROMIUM_BUILD);
                if (!Files.exists(chromiumDir)) {
                    log.info("解压内置浏览器: {}", zipFile);
                    unzip(zipFile, chromiumDir);
                }
                Path exec = getChromiumExecutable(chromiumDir);
                if (exec != null) {
                    return exec;
                }
            }
        } catch (Exception e) {
            log.warn("在 {} 查找内置浏览器失败", baseDir, e);
        }
        return null;
    }

    private Path getChromiumExecutable(Path chromiumDir) {
        if (chromiumDir == null || !Files.exists(chromiumDir)) return null;
        String os = System.getProperty("os.name", "").toLowerCase();
        Path exec;
        if (os.contains("win")) {
            exec = chromiumDir.resolve("chrome-win").resolve("chrome.exe");
        } else if (os.contains("mac")) {
            exec = chromiumDir.resolve("chrome-mac").resolve("Chromium.app").resolve("Contents").resolve("MacOS").resolve("Chromium");
        } else {
            exec = chromiumDir.resolve("chrome-linux").resolve("chrome");
        }
        return Files.exists(exec) ? exec : null;
    }

    private Path findBrowserZip(Path browsersDir) {
        if (browsersDir == null || !Files.exists(browsersDir)) return null;
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        String zipName;
        if (os.contains("win")) {
            zipName = "chromium-win64.zip";
        } else if (os.contains("mac")) {
            zipName = arch.contains("aarch64") ? "chromium-mac-arm64.zip" : "chromium-mac.zip";
        } else {
            zipName = "chromium-linux.zip";
        }
        Path zip = browsersDir.resolve(zipName);
        return Files.exists(zip) ? zip : null;
    }

    private void unzip(Path zipFile, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(Files.newInputStream(zipFile))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path entryPath = targetDir.resolve(entry.getName());
                if (entry.isDirectory()) {
                    Files.createDirectories(entryPath);
                } else {
                    Files.createDirectories(entryPath.getParent());
                    Files.copy(zis, entryPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                zis.closeEntry();
            }
        }
    }

    private synchronized void ensureBrowser() {
        if (page != null && !page.isClosed()) {
            return;
        }
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
            context = null;
        }
        if (browser != null) {
            try {
                browser.close();
            } catch (Exception ignored) {
            }
            browser = null;
        }
        List<String> args = new ArrayList<>();
        args.add("--no-sandbox");
        args.add("--disable-setuid-sandbox");
        args.add("--disable-dev-shm-usage");
        args.add("--disable-gpu");
        BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions()
                .setHeadless(false)
                .setArgs(args);
        if (browserPath != null) {
            launchOptions.setExecutablePath(Paths.get(browserPath));
        }
        browser = playwright.chromium().launch(launchOptions);
        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 720));
        page = context.newPage();
        log.info("浏览器已启动");
    }

    private String findSystemBrowser() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            return findBrowserWindows();
        } else if (os.contains("mac")) {
            return findBrowserMac();
        } else {
            return findBrowserLinux();
        }
    }

    private String findBrowserWindows() {
        List<String> candidates = new ArrayList<>();
        String localAppData = System.getenv("LOCALAPPDATA");
        String programFiles = System.getenv("PROGRAMFILES");
        String programFilesX86 = System.getenv("PROGRAMFILES(X86)");

        if (localAppData != null) {
            candidates.add(localAppData + "\\Google\\Chrome\\Application\\chrome.exe");
            candidates.add(localAppData + "\\Microsoft\\Edge\\Application\\msedge.exe");
        }
        if (programFiles != null) {
            candidates.add(programFiles + "\\Google\\Chrome\\Application\\chrome.exe");
            candidates.add(programFiles + "\\Microsoft\\Edge\\Application\\msedge.exe");
        }
        if (programFilesX86 != null) {
            candidates.add(programFilesX86 + "\\Google\\Chrome\\Application\\chrome.exe");
            candidates.add(programFilesX86 + "\\Microsoft\\Edge\\Application\\msedge.exe");
        }

        for (String path : candidates) {
            if (Files.exists(Path.of(path))) {
                return path;
            }
        }
        return null;
    }

    private String findBrowserMac() {
        String[] candidates = {
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"
        };
        for (String path : candidates) {
            if (Files.exists(Path.of(path))) {
                return path;
            }
        }
        return null;
    }

    private String findBrowserLinux() {
        String[] names = {"google-chrome", "chromium-browser", "chromium", "microsoft-edge"};
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                for (String name : names) {
                    Path p = Path.of(dir, name);
                    if (Files.exists(p)) {
                        return p.toString();
                    }
                }
            }
        }
        return null;
    }

    @Override
    public void close() {
        if (page != null) {
            try {
                page.close();
            } catch (Exception ignored) {
            }
            page = null;
        }
        if (context != null) {
            try {
                context.close();
            } catch (Exception ignored) {
            }
            context = null;
        }
        if (browser != null) {
            try {
                browser.close();
            } catch (Exception ignored) {
            }
            browser = null;
        }
        if (playwright != null) {
            try {
                playwright.close();
            } catch (Exception ignored) {
            }
            playwright = null;
        }
        log.info("内置 Playwright MCP Provider 已关闭");
    }

    @Override
    public List<McpTool> listTools() {
        List<McpTool> tools = new ArrayList<>();
        tools.add(makeTool("browser_navigate", "导航到指定 URL", schema("url", "string", "目标网址", true)));
        tools.add(makeTool("browser_go_back", "浏览器后退", emptySchema()));
        tools.add(makeTool("browser_go_forward", "浏览器前进", emptySchema()));
        tools.add(makeTool("browser_click", "点击页面元素", schema("selector", "string", "CSS 选择器", true)));
        tools.add(makeTool("browser_hover", "悬停在页面元素上", schema("selector", "string", "CSS 选择器", true)));
        tools.add(makeTool("browser_fill", "在输入框中填充文本",
                schemaTwo("selector", "string", "CSS 选择器", true,
                        "value", "string", "要输入的文本", true)));
        tools.add(makeTool("browser_select_option", "选择下拉框选项",
                schemaTwo("selector", "string", "CSS 选择器", true,
                        "value", "string", "选项值或文本", true)));
        tools.add(makeTool("browser_press", "在元素上按键",
                schemaTwo("selector", "string", "CSS 选择器（可选，默认为 body）", false,
                        "key", "string", "按键名称，如 Enter、Tab、Escape", true)));
        tools.add(makeTool("browser_screenshot", "截取当前页面截图，返回 base64", emptySchema()));
        tools.add(makeTool("browser_snapshot", "获取当前页面可交互元素结构快照", emptySchema()));
        tools.add(makeTool("browser_pdf", "将当前页面导出为 PDF，返回 base64", emptySchema()));
        tools.add(makeTool("browser_close", "关闭浏览器并释放资源", emptySchema()));
        return tools;
    }

    @Override
    public String callTool(String toolName, Map<String, Object> args) {
        try {
            ensureBrowser();
            return switch (toolName) {
                case "browser_navigate" -> doNavigate(args);
                case "browser_go_back" -> doGoBack();
                case "browser_go_forward" -> doGoForward();
                case "browser_click" -> doClick(args);
                case "browser_hover" -> doHover(args);
                case "browser_fill" -> doFill(args);
                case "browser_select_option" -> doSelectOption(args);
                case "browser_press" -> doPress(args);
                case "browser_screenshot" -> doScreenshot();
                case "browser_snapshot" -> doSnapshot();
                case "browser_pdf" -> doPdf();
                case "browser_close" -> doClose();
                default -> "错误: 未知工具: " + toolName;
            };
        } catch (Exception e) {
            log.error("Playwright 工具执行失败: {}", toolName, e);
            return "错误: " + e.getMessage();
        }
    }

    private String doNavigate(Map<String, Object> args) {
        String url = str(args, "url");
        if (url == null || url.isEmpty()) {
            return "错误: 缺少参数 url";
        }
        page.navigate(url, new Page.NavigateOptions()
                .setWaitUntil(WaitUntilState.LOAD));
        return "导航成功: " + page.url() + "\n标题: " + page.title();
    }

    private String doGoBack() {
        page.goBack();
        return "后退成功: " + page.url() + "\n标题: " + page.title();
    }

    private String doGoForward() {
        page.goForward();
        return "前进成功: " + page.url() + "\n标题: " + page.title();
    }

    private String doClick(Map<String, Object> args) {
        String selector = str(args, "selector");
        page.click(selector);
        return "点击成功: " + selector;
    }

    private String doHover(Map<String, Object> args) {
        String selector = str(args, "selector");
        page.hover(selector);
        return "悬停成功: " + selector;
    }

    private String doFill(Map<String, Object> args) {
        String selector = str(args, "selector");
        String value = str(args, "value");
        page.fill(selector, value);
        return "填充成功: " + selector + " = " + value;
    }

    private String doSelectOption(Map<String, Object> args) {
        String selector = str(args, "selector");
        String value = str(args, "value");
        page.selectOption(selector, value);
        return "选择成功: " + selector + " = " + value;
    }

    private String doPress(Map<String, Object> args) {
        String selector = str(args, "selector");
        if (selector == null || selector.isEmpty()) {
            selector = "body";
        }
        String key = str(args, "key");
        page.press(selector, key);
        return "按键成功: " + selector + " [" + key + "]";
    }

    private String doScreenshot() {
        byte[] bytes = page.screenshot(new Page.ScreenshotOptions().setFullPage(true));
        String base64 = Base64.getEncoder().encodeToString(bytes);
        return "截图成功 (base64):\n" + base64;
    }

    @SuppressWarnings("unchecked")
    private String doSnapshot() {
        String title = page.title();
        String url = page.url();
        StringBuilder sb = new StringBuilder();
        sb.append("页面标题: ").append(title).append("\n");
        sb.append("URL: ").append(url).append("\n\n");

        List<Map<String, Object>> elements = (List<Map<String, Object>>) page.evaluate("() => {\n" +
                "  const els = document.querySelectorAll('a, button, input, select, textarea, [role=\"button\"], [role=\"link\"], [role=\"checkbox\"], [role=\"radio\"], [role=\"tab\"], [role=\"textbox\"], [role=\"combobox\"]');\n" +
                "  const result = [];\n" +
                "  els.forEach((el, i) => {\n" +
                "    const tag = el.tagName.toLowerCase();\n" +
                "    const type = el.type || '';\n" +
                "    const text = (el.innerText || el.textContent || el.value || el.placeholder || '').trim().substring(0, 80);\n" +
                "    const ariaLabel = el.getAttribute('aria-label') || '';\n" +
                "    const name = el.getAttribute('name') || '';\n" +
                "    const id = el.id ? '#' + el.id : '';\n" +
                "    let selector = tag;\n" +
                "    if (id) selector += id;\n" +
                "    else if (el.className && typeof el.className === 'string' && el.className.trim()) selector += '.' + el.className.trim().split(/\\s+/)[0];\n" +
                "    else selector += ':nth-child(' + (Array.from(el.parentElement.children).indexOf(el) + 1) + ')';\n" +
                "    result.push({index: i, tag, type, text, ariaLabel, name, selector});\n" +
                "  });\n" +
                "  return result;\n" +
                "}");

        if (elements == null || elements.isEmpty()) {
            sb.append("(页面无可交互元素)\n");
            return sb.toString();
        }

        sb.append("可交互元素列表 (可通过 CSS selector 或 index 引用):\n");
        for (int i = 0; i < elements.size(); i++) {
            Map<String, Object> el = elements.get(i);
            sb.append("[").append(i).append("] <").append(el.get("tag"));
            String type = (String) el.get("type");
            if (type != null && !type.isEmpty()) {
                sb.append(" type=\"").append(type).append("\"");
            }
            sb.append(">");
            String text = (String) el.get("text");
            if (text != null && !text.isEmpty()) {
                sb.append(" text=\"").append(text).append("\"");
            }
            String ariaLabel = (String) el.get("ariaLabel");
            if (ariaLabel != null && !ariaLabel.isEmpty()) {
                sb.append(" aria-label=\"").append(ariaLabel).append("\"");
            }
            sb.append(" selector=\"").append(el.get("selector")).append("\"");
            sb.append("\n");
        }
        return sb.toString();
    }

    private String doPdf() {
        byte[] bytes = page.pdf(new Page.PdfOptions());
        String base64 = Base64.getEncoder().encodeToString(bytes);
        return "PDF 生成成功 (base64):\n" + base64;
    }

    private String doClose() {
        close();
        return "浏览器已关闭";
    }

    private static String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v == null ? null : v.toString();
    }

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
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        p.put("description", desc);
        props.put(prop, p);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        if (required) {
            map.put("required", List.of(prop));
        }
        return toSchema(map);
    }

    private static McpSchema.JsonSchema schemaTwo(String p1, String t1, String d1, boolean r1,
                                                   String p2, String t2, String d2, boolean r2) {
        Map<String, Object> props = new LinkedHashMap<>();
        Map<String, Object> m1 = new LinkedHashMap<>();
        m1.put("type", t1);
        m1.put("description", d1);
        props.put(p1, m1);
        Map<String, Object> m2 = new LinkedHashMap<>();
        m2.put("type", t2);
        m2.put("description", d2);
        props.put(p2, m2);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        List<String> req = new ArrayList<>();
        if (r1) req.add(p1);
        if (r2) req.add(p2);
        if (!req.isEmpty()) {
            map.put("required", req);
        }
        return toSchema(map);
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