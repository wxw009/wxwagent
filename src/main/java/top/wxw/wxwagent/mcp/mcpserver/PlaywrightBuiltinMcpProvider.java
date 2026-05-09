package top.wxw.wxwagent.mcp.mcpserver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.impl.TargetClosedError;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.WaitForSelectorState;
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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 内置 Playwright MCP Provider，对齐官方 @playwright/mcp (microsoft/playwright)。
 * 提供基于 accessibility tree ref 定位的浏览器自动化工具能力。
 */
@Slf4j
public class PlaywrightBuiltinMcpProvider implements BuiltinMcpProvider {

    private static final String NAME = "Playwright";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CHROMIUM_BUILD = "1148";

    // ── Playwright 实例 ─────────────────────────────────────────────────────
    private Playwright playwright;
    private Browser browser;
    private BrowserContext context;
    private Page page;
    private String browserPath;

    // ── Ref 系统（accessibility snapshot 定位） ──────────────────────────────
    private final Map<String, RefEntry> refMap = new LinkedHashMap<>();

    // ── Tab 管理 ────────────────────────────────────────────────────────────
    private final List<Page> allPages = new ArrayList<>();
    private int activePageIndex = -1;

    // ── Console / Network 缓存 ───────────────────────────────────────────────
    private final Queue<String> consoleMessages = new ConcurrentLinkedQueue<>();
    private final List<RequestInfo> networkRequests = new ArrayList<>();
    private boolean consoleListenerSet = false;
    private boolean networkListenerSet = false;

    // ── helper records ──────────────────────────────────────────────────────
    private record RefEntry(String role, String name, String ref, int index) {}
    private record RequestInfo(String method, String url, int status, String statusText, String resourceType, String failureText,
                               String postData, String responseHeaders, String requestHeaders) {}

    // ═══════════════════════════════════════════════════════════════════════════
    // 生命周期
    // ═══════════════════════════════════════════════════════════════════════════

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

    @Override
    public void close() {
        closeAllPages();
        if (browser != null) {
            try { browser.close(); } catch (Exception ignored) {}
            browser = null;
        }
        if (playwright != null) {
            try { playwright.close(); } catch (Exception ignored) {}
            playwright = null;
        }
        log.info("内置 Playwright MCP Provider 已关闭");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 浏览器定位（与之前一致）
    // ═══════════════════════════════════════════════════════════════════════════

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
        if (fromApp != null) return fromApp;
        if (!workDir.equals(appDir)) {
            Path fromWork = tryFindBrowserInDir(workDir);
            if (fromWork != null) return fromWork;
        }
        return null;
    }

    private Path tryFindBrowserInDir(Path baseDir) {
        Path browsersDir = baseDir.resolve("vendor/playwright-browsers");
        try {
            Path extractedDir = browsersDir.resolve("chromium-" + CHROMIUM_BUILD);
            Path extractedExec = getChromiumExecutable(extractedDir);
            if (extractedExec != null) return extractedExec;
            Path zipFile = findBrowserZip(browsersDir);
            if (zipFile != null) {
                Path chromiumDir = browsersDir.resolve("chromium-" + CHROMIUM_BUILD);
                if (!Files.exists(chromiumDir)) {
                    log.info("解压内置浏览器: {}", zipFile);
                    unzip(zipFile, chromiumDir);
                }
                Path exec = getChromiumExecutable(chromiumDir);
                if (exec != null) return exec;
            }
        } catch (Exception e) {
            log.warn("在 {} 查找内置浏览器失败", browsersDir, e);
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

    private String findSystemBrowser() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) return findBrowserWindows();
        else if (os.contains("mac")) return findBrowserMac();
        else return findBrowserLinux();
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
            if (Files.exists(Path.of(path))) return path;
        }
        return null;
    }

    private String findBrowserMac() {
        String[] candidates = {
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"
        };
        for (String path : candidates) {
            if (Files.exists(Path.of(path))) return path;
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
                    if (Files.exists(p)) return p.toString();
                }
            }
        }
        return null;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 浏览器启动 & Tab 管理（改进版）
    // ═══════════════════════════════════════════════════════════════════════════

    private synchronized void ensureBrowser() {
        // 检查 browser 是否断开
        if (browser != null && !browser.isConnected()) {
            log.warn("浏览器已断开，重建连接");
            closeAllPages();
            try { browser.close(); } catch (Exception ignored) {}
            browser = null;
            context = null;
            page = null;
        }
        // 检查 page 是否存活
        if (page != null) {
            try {
                page.title(); // 探测 page 是否可用
                return;
            } catch (Exception e) {
                log.warn("页面不可用，重建浏览器: {}", e.getMessage());
                closeAllPages();
                page = null;
                context = null;
                if (browser != null) {
                    try { browser.close(); } catch (Exception ignored) {}
                    browser = null;
                }
            }
        }

        // 主动关闭旧实例
        if (context != null) {
            try { context.close(); } catch (Exception ignored) {}
            context = null;
        }
        if (browser != null) {
            try { browser.close(); } catch (Exception ignored) {}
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
        Browser.NewContextOptions ctxOpts = new Browser.NewContextOptions()
                .setViewportSize(1280, 720);
        context = browser.newContext(ctxOpts);
        page = context.newPage();
        page.setDefaultTimeout(30000);

        // Tab 管理
        allPages.clear();
        allPages.add(page);
        activePageIndex = 0;

        // Console / Network 监听
        setupConsoleListener(page);
        setupNetworkListeners(page);

        log.info("浏览器已启动");
    }

    private Page ensurePage() {
        ensureBrowser();
        return page;
    }

    private void closeAllPages() {
        for (int i = allPages.size() - 1; i >= 0; i--) {
            try { allPages.get(i).close(); } catch (Exception ignored) {}
        }
        allPages.clear();
        activePageIndex = -1;
        page = null;
        refMap.clear();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Console / Network 监听
    // ═══════════════════════════════════════════════════════════════════════════

    private void setupConsoleListener(Page p) {
        consoleMessages.clear();
        if (!consoleListenerSet) {
            consoleListenerSet = true;
        }
        p.onConsoleMessage(msg -> {
            String text = "[" + msg.type() + "] " + msg.text();
            consoleMessages.add(text);
        });
    }

    private void setupNetworkListeners(Page p) {
        networkRequests.clear();
        if (!networkListenerSet) {
            networkListenerSet = true;
        }
        p.onRequest(req -> {
            networkRequests.add(new RequestInfo(
                    req.method(), req.url(), 0, "", req.resourceType(),
                    null, req.postData(), null, renderHeaders(req.headers())));
        });
        p.onResponse(res -> {
            for (int i = networkRequests.size() - 1; i >= 0; i--) {
                RequestInfo ri = networkRequests.get(i);
                if (ri.url.equals(res.url()) && ri.status == 0) {
                    networkRequests.set(i, new RequestInfo(
                            ri.method, ri.url, res.status(), res.statusText(), ri.resourceType,
                            ri.failureText, ri.postData, renderHeaders(res.headers()), ri.requestHeaders));
                    break;
                }
            }
        });
        p.onRequestFailed(req -> {
            for (int i = networkRequests.size() - 1; i >= 0; i--) {
                RequestInfo ri = networkRequests.get(i);
                if (ri.url.equals(req.url()) && ri.status == 0) {
                    networkRequests.set(i, new RequestInfo(
                            ri.method, ri.url, 0, "", ri.resourceType,
                            req.failure(),
                            ri.postData, null, ri.requestHeaders));
                    break;
                }
            }
        });
    }

    private static String renderHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        }
        return sb.toString().trim();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Ref 系统 — 元素定位解析
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 根据 target (ref 字符串) 解析为 Playwright Locator。
     * 支持的格式：@1, @2, button "Submit", textbox "Search" 等
     */
    private Locator resolveLocator(String target) {
        if (target == null || target.isEmpty()) {
            throw new IllegalArgumentException("target 不能为空");
        }

        // 尝试 ref 格式: @1, @2 ...
        if (target.startsWith("@")) {
            RefEntry entry = refMap.get(target);
            if (entry != null) {
                return buildLocatorByRole(entry.role, entry.name);
            }
            throw new IllegalArgumentException("无效的 ref: " + target + "。请先调用 browser_snapshot 获取最新的页面快照。");
        }

        // 尝试 CSS selector 回退
        try {
            Locator loc = page.locator(target);
            if (loc.count() > 0) {
                return loc;
            }
        } catch (Exception ignored) {}

        throw new IllegalArgumentException("无法解析 target: " + target + "。请使用 ref (@1, @2...) 或有效的 CSS selector。");
    }

    /**
     * 根据 ARIA role 和 name 构建 Locator
     */
    private Locator buildLocatorByRole(String role, String name) {
        AriaRole ariaRole = mapToAriaRole(role);
        if (ariaRole == null) {
            // fallback: 使用内部 aria 选择器
            return page.locator("[role=\"" + role + "\"][aria-label=\"" + name + "\"]");
        }
        Page.GetByRoleOptions opts = new Page.GetByRoleOptions();
        if (name != null && !name.isEmpty()) {
            opts.setName(name);
        }
        return page.getByRole(ariaRole, opts);
    }

    private AriaRole mapToAriaRole(String role) {
        if (role == null) return null;
        return switch (role.toLowerCase()) {
            case "button" -> AriaRole.BUTTON;
            case "link" -> AriaRole.LINK;
            case "textbox" -> AriaRole.TEXTBOX;
            case "combobox" -> AriaRole.COMBOBOX;
            case "checkbox" -> AriaRole.CHECKBOX;
            case "radio" -> AriaRole.RADIO;
            case "heading" -> AriaRole.HEADING;
            case "img", "image" -> AriaRole.IMG;
            case "list" -> AriaRole.LIST;
            case "listitem" -> AriaRole.LISTITEM;
            case "option" -> AriaRole.OPTION;
            case "tab" -> AriaRole.TAB;
            case "tabpanel" -> AriaRole.TABPANEL;
            case "menu" -> AriaRole.MENU;
            case "menuitem" -> AriaRole.MENUITEM;
            case "dialog" -> AriaRole.DIALOG;
            case "alert" -> AriaRole.ALERT;
            case "banner" -> AriaRole.BANNER;
            case "navigation" -> AriaRole.NAVIGATION;
            case "main" -> AriaRole.MAIN;
            case "complementary" -> AriaRole.COMPLEMENTARY;
            case "contentinfo" -> AriaRole.CONTENTINFO;
            case "form" -> AriaRole.FORM;
            case "search" -> AriaRole.SEARCH;
            case "separator" -> AriaRole.SEPARATOR;
            case "scrollbar" -> AriaRole.SCROLLBAR;
            case "spinbutton" -> AriaRole.SPINBUTTON;
            case "slider" -> AriaRole.SLIDER;
            case "grid" -> AriaRole.GRID;
            case "gridcell" -> AriaRole.GRIDCELL;
            case "row" -> AriaRole.ROW;
            case "rowgroup" -> AriaRole.ROWGROUP;
            case "columnheader" -> AriaRole.COLUMNHEADER;
            case "rowheader" -> AriaRole.ROWHEADER;
            case "table" -> AriaRole.TABLE;
            case "tree" -> AriaRole.TREE;
            case "treeitem" -> AriaRole.TREEITEM;
            case "article" -> AriaRole.ARTICLE;
            case "group" -> AriaRole.GROUP;
            case "region" -> AriaRole.REGION;
            case "toolbar" -> AriaRole.TOOLBAR;
            case "tooltip" -> AriaRole.TOOLTIP;
            case "meter" -> AriaRole.METER;
            case "progressbar" -> AriaRole.PROGRESSBAR;
            case "switch" -> AriaRole.SWITCH;
            default -> null;
        };
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Snapshot 构建（DOM-based，对齐官方 accessibility tree 格式）
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * 获取当前页面 snapshot 文本，自动重建 ref 映射。
     * Java Playwright 没有 Accessibility API，使用 DOM evaluate 替代。
     */
    private String buildSnapshotText(Integer depth, Boolean boxes) {
        if (page == null) return "(浏览器未启动)";
        try {
            refMap.clear();
            StringBuilder sb = new StringBuilder();
            sb.append("### 页面快照\n");
            sb.append("标题: ").append(page.title()).append("\n");
            sb.append("URL: ").append(page.url()).append("\n\n");
            buildDomSnapshot(sb, depth, boxes);
            return sb.toString();
        } catch (Exception e) {
            log.warn("Snapshot 构建失败", e);
            return "(快照构建失败: " + e.getMessage() + ")";
        }
    }

    /** DOM-based snapshot，生成类似 accessibility tree 的 ref 格式输出 */
    @SuppressWarnings("unchecked")
    private void buildDomSnapshot(StringBuilder sb, Integer maxDepth, Boolean includeBoxes) {
        String js = SNAPSHOT_JS;
        List<Map<String, Object>> elements;
        try {
            elements = (List<Map<String, Object>>) page.evaluate(js);
        } catch (Exception e) {
            log.warn("DOM snapshot JS 执行失败", e);
            sb.append("(DOM snapshot 不可用: ").append(e.getMessage()).append(")\n");
            return;
        }
        if (elements == null || elements.isEmpty()) {
            sb.append("(页面无可交互元素)\n");
            return;
        }

        int maxD = maxDepth != null ? maxDepth : 100;
        int refCount = 0;
        for (Map<String, Object> el : elements) {
            int level = ((Number) el.getOrDefault("level", 0)).intValue();
            if (level >= maxD) continue;

            String role = (String) el.get("role");
            String name = (String) el.get("name");
            if (name == null) name = "";

            refCount++;
            String ref = "@" + refCount;
            refMap.put(ref, new RefEntry(role, name, ref, refCount));

            sb.append("  ".repeat(Math.min(level, 8)));
            sb.append("- ").append(role);
            if (!name.isEmpty()) {
                sb.append(" \"").append(name).append("\"");
            }
            sb.append(" [ref=").append(ref).append("]");

            // 状态标签
            List<String> states = new ArrayList<>();
            if (isTrue(el.get("checked"))) states.add("checked");
            if (isTrue(el.get("disabled"))) states.add("disabled");
            if (isTrue(el.get("selected"))) states.add("selected");
            if (isTrue(el.get("required"))) states.add("required");
            if (isTrue(el.get("readonly"))) states.add("readonly");
            if (!states.isEmpty()) {
                sb.append(" [").append(String.join(", ", states)).append("]");
            }

            // value
            Object value = el.get("value");
            if (value != null) {
                String v = value.toString();
                if (!v.isEmpty() && v.length() <= 50) {
                    sb.append(" = \"").append(v).append("\"");
                }
            }

            // bounding box
            if (includeBoxes != null && includeBoxes) {
                Object box = el.get("box");
                if (box instanceof Map) {
                    Map<String, Object> b = (Map<String, Object>) box;
                    sb.append(" [box: ").append(b.get("x")).append(",").append(b.get("y"))
                      .append(" ").append(b.get("width")).append("×").append(b.get("height")).append("]");
                }
            }

            sb.append("\n");
        }
    }

    private static boolean isTrue(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return s.equalsIgnoreCase("true");
        return false;
    }

    /**
     * JS 函数：遍历 DOM 查找可交互元素，计算 ARIA role 和 accessible name。
     * 返回 List<Map>，每个 Map 包含 role, name, tag, level, value, checked, disabled 等字段。
     */
    private static final String SNAPSHOT_JS = "() => {\n" +
            "  const result = [];\n" +
            "  const selectors = 'a[href],button,input,select,textarea,[role],[tabindex]:not([tabindex=\"-1\"]),h1,h2,h3,h4,h5,h6,summary';\n" +
            "\n" +
            "  function getImplicitRole(el) {\n" +
            "    const tag = el.tagName.toLowerCase();\n" +
            "    const type = (el.getAttribute('type') || '').toLowerCase();\n" +
            "    if (tag === 'button') return 'button';\n" +
            "    if (tag === 'a' && el.hasAttribute('href')) return 'link';\n" +
            "    if (tag === 'input') {\n" +
            "      if (type === 'checkbox') return 'checkbox';\n" +
            "      if (type === 'radio') return 'radio';\n" +
            "      if (type === 'submit' || type === 'button' || type === 'reset') return 'button';\n" +
            "      if (type === 'range') return 'slider';\n" +
            "      if (type === 'number') return 'spinbutton';\n" +
            "      if (type === 'image') return 'button';\n" +
            "      return 'textbox';\n" +
            "    }\n" +
            "    if (tag === 'select') return 'combobox';\n" +
            "    if (tag === 'textarea') return 'textbox';\n" +
            "    if (tag === 'img') return 'img';\n" +
            "    if (/^h[1-6]$/.test(tag)) return 'heading';\n" +
            "    if (tag === 'summary') return 'button';\n" +
            "    if (tag === 'nav') return 'navigation';\n" +
            "    if (tag === 'main') return 'main';\n" +
            "    if (tag === 'form') return 'form';\n" +
            "    if (tag === 'table') return 'table';\n" +
            "    if (tag === 'dialog') return 'dialog';\n" +
            "    return null;\n" +
            "  }\n" +
            "\n" +
            "  function getAccessibleName(el) {\n" +
            "    const ariaLabel = el.getAttribute('aria-label');\n" +
            "    if (ariaLabel && ariaLabel.trim()) return ariaLabel.trim().substring(0, 80);\n" +
            "    const labelledBy = el.getAttribute('aria-labelledby');\n" +
            "    if (labelledBy) {\n" +
            "      const texts = labelledBy.split(/\\s+/).map(id => {\n" +
            "        const labelEl = document.getElementById(id);\n" +
            "        return labelEl ? labelEl.textContent.trim() : '';\n" +
            "      }).filter(Boolean);\n" +
            "      if (texts.length) return texts.join(' ').substring(0, 80);\n" +
            "    }\n" +
            "    if (el.id) {\n" +
            "      const labelEl = document.querySelector('label[for=\"' + CSS.escape(el.id) + '\"]');\n" +
            "      if (labelEl) {\n" +
            "        const text = labelEl.textContent.trim();\n" +
            "        if (text) return text.substring(0, 80);\n" +
            "      }\n" +
            "    }\n" +
            "    const text = (el.innerText || el.textContent || '').trim();\n" +
            "    if (text && text.length <= 80) return text;\n" +
            "    const placeholder = el.getAttribute('placeholder');\n" +
            "    if (placeholder) return placeholder.trim().substring(0, 80);\n" +
            "    const title = el.getAttribute('title');\n" +
            "    if (title) return title.trim().substring(0, 80);\n" +
            "    return '';\n" +
            "  }\n" +
            "\n" +
            "  function getLevel(el) {\n" +
            "    let level = 0;\n" +
            "    let current = el.parentElement;\n" +
            "    while (current) {\n" +
            "      if (current.getAttribute('role') || /^(nav|main|form|table|section|article|aside|header|footer|dialog|ul|ol|dl)$/i.test(current.tagName)) {\n" +
            "        level++;\n" +
            "      }\n" +
            "      current = current.parentElement;\n" +
            "    }\n" +
            "    return Math.min(level, 8);\n" +
            "  }\n" +
            "\n" +
            "  function getBox(el) {\n" +
            "    const r = el.getBoundingClientRect();\n" +
            "    return { x: Math.round(r.x), y: Math.round(r.y), width: Math.round(r.width), height: Math.round(r.height) };\n" +
            "  }\n" +
            "\n" +
            "  document.querySelectorAll(selectors).forEach(el => {\n" +
            "    let role = el.getAttribute('role');\n" +
            "    if (!role) role = getImplicitRole(el);\n" +
            "    if (!role) return;\n" +
            "    const name = getAccessibleName(el);\n" +
            "    const box = getBox(el);\n" +
            "    result.push({\n" +
            "      role: role,\n" +
            "      name: name,\n" +
            "      tag: el.tagName.toLowerCase(),\n" +
            "      level: getLevel(el),\n" +
            "      value: el.value || null,\n" +
            "      checked: el.checked || el.getAttribute('aria-checked') === 'true' || null,\n" +
            "      disabled: el.disabled || el.getAttribute('aria-disabled') === 'true' || null,\n" +
            "      selected: el.getAttribute('aria-selected') === 'true' || null,\n" +
            "      required: el.required || el.getAttribute('aria-required') === 'true' || null,\n" +
            "      readonly: el.readOnly || el.getAttribute('aria-readonly') === 'true' || null,\n" +
            "      box: box\n" +
            "    });\n" +
            "  });\n" +
            "  return result;\n" +
            "}";

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具注册
    // ═══════════════════════════════════════════════════════════════════════════

    @Override
    public List<McpTool> listTools() {
        List<McpTool> tools = new ArrayList<>();

        // ── 导航类 ──
        tools.add(makeTool("browser_navigate", "导航到指定 URL，返回页面快照",
                schema("url", "string", "目标网址", true)));
        tools.add(makeTool("browser_navigate_back", "浏览器后退到上一页并返回快照",
                emptySchema()));
        tools.add(makeTool("browser_go_back", "浏览器后退 (deprecated, use browser_navigate_back)",
                emptySchema()));
        tools.add(makeTool("browser_navigate_forward", "浏览器前进到下一页并返回快照",
                emptySchema()));
        tools.add(makeTool("browser_go_forward", "浏览器前进 (deprecated, use browser_navigate_forward)",
                emptySchema()));
        tools.add(makeTool("browser_reload", "刷新当前页面并返回快照",
                emptySchema()));

        // ── 交互类（ref-based 定位） ──
        tools.add(makeTool("browser_click", "点击页面元素。使用 snapshot 返回的 ref 或 CSS selector 定位。",
                schemaElementTarget("element", "人类可读的元素描述，用于获取交互权限",
                        "target", "来自页面快照的精确 ref（如 @1）或 CSS selector", true)
                        .withExtra("doubleClick", "boolean", "是否双击", false)
                        .withExtra("button", "string", "鼠标按钮: left, right, middle", false)
                        .withExtra("modifiers", "array", "修饰键: Alt, Control, ControlOrMeta, Meta, Shift", false)
                        .build()
        ));
        tools.add(makeTool("browser_hover", "悬停在页面元素上",
                schemaElementTarget("element", "人类可读的元素描述",
                        "target", "来自页面快照的精确 ref 或 CSS selector", true)
                        .build()
        ));
        tools.add(makeTool("browser_type", "在可编辑元素中输入文本",
                schemaType()));
        tools.add(makeTool("browser_fill", "在输入框中填充文本 (deprecated, use browser_type)",
                schemaTwo("selector", "string", "CSS 选择器", true,
                        "value", "string", "要输入的文本", true)));
        tools.add(makeTool("browser_select_option", "选择下拉框选项",
                schemaSelectOption()));
        tools.add(makeTool("browser_press_key", "在页面上按键",
                schemaOne("key", "string", "按键名称，如 Enter, Tab, Escape, ArrowLeft, a", true)));
        tools.add(makeTool("browser_press", "在元素上按键 (deprecated, use browser_press_key)",
                schemaTwo("selector", "string", "CSS 选择器（可选，默认 body）", false,
                        "key", "string", "按键名称", true)));
        tools.add(makeTool("browser_drag", "拖拽元素从起始位置到目标位置",
                schemaDrag()));

        // ── 读取类 ──
        tools.add(makeTool("browser_snapshot", "获取当前页面 accessibility tree 结构快照，返回可交互元素列表及其 ref",
                schemaSnapshot()));
        tools.add(makeTool("browser_screenshot", "截取当前页面截图，返回 base64",
                schemaScreenshot()));
        tools.add(makeTool("browser_pdf", "将当前页面导出为 PDF，返回 base64", emptySchema()));
        tools.add(makeTool("browser_evaluate", "在页面或元素上执行 JavaScript 表达式",
                schemaEvaluate()));
        tools.add(makeTool("browser_console_messages", "返回所有控制台消息",
                schemaConsoleMessages()));
        tools.add(makeTool("browser_network_requests", "返回页面加载以来的网络请求列表",
                schemaNetworkRequests()));

        // ── 工具类 ──
        tools.add(makeTool("browser_wait_for", "等待指定时间、文本出现或消失",
                schemaWaitFor()));
        tools.add(makeTool("browser_resize", "调整浏览器视口大小",
                schemaTwo("width", "number", "宽度（像素）", true,
                        "height", "number", "高度（像素）", true)));
        tools.add(makeTool("browser_tabs", "管理浏览器标签页：列出、新建、关闭、切换",
                schemaTabs()));
        tools.add(makeTool("browser_close", "关闭浏览器并释放所有资源", emptySchema()));

        return tools;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具调用分发
    // ═══════════════════════════════════════════════════════════════════════════

    @Override
    public String callTool(String toolName, Map<String, Object> args) {
        try {
            // 需要浏览器启动的工具
            return switch (toolName) {
                case "browser_navigate"          -> doNavigate(args);
                case "browser_navigate_back",
                     "browser_go_back"           -> doNavigateBack();
                case "browser_navigate_forward",
                     "browser_go_forward"        -> doNavigateForward();
                case "browser_reload"            -> doReload();
                case "browser_click"             -> doClick(args);
                case "browser_hover"             -> doHover(args);
                case "browser_type",
                     "browser_fill"              -> doType(args);
                case "browser_select_option"     -> doSelectOption(args);
                case "browser_press_key",
                     "browser_press"             -> doPressKey(args);
                case "browser_drag"              -> doDrag(args);
                case "browser_snapshot"          -> doSnapshot(args);
                case "browser_screenshot"        -> doScreenshot(args);
                case "browser_pdf"               -> doPdf();
                case "browser_evaluate"          -> doEvaluate(args);
                case "browser_console_messages"  -> doConsoleMessages(args);
                case "browser_network_requests"  -> doNetworkRequests(args);
                case "browser_wait_for"          -> doWaitFor(args);
                case "browser_resize"            -> doResize(args);
                case "browser_tabs"              -> doTabs(args);
                case "browser_close"             -> { doClose(); yield "浏览器已关闭"; }
                default                          -> "错误: 未知工具: " + toolName;
            };
        } catch (TimeoutError e) {
            log.error("Playwright 工具超时: {} (当前 URL: {})", toolName, page != null ? page.url() : "N/A");
            return "错误: 操作超时 (30s)。当前页面 URL: " + (page != null ? page.url() : "N/A")
                    + "\n建议: 使用 browser_snapshot 查看页面状态，或使用 browser_wait_for 等待页面加载完成。\n详情: " + e.getMessage();
        } catch (TargetClosedError e) {
            log.error("Playwright 目标已关闭: {} — 正在重建浏览器", toolName, e);
            closeAllPages();
            if (browser != null) { try { browser.close(); } catch (Exception ignored) {} }
            browser = null;
            context = null;
            return "错误: 浏览器页面已关闭。请在后续调用中重试，浏览器将自动重建。详情: " + e.getMessage();
        } catch (Exception e) {
            log.error("Playwright 工具执行失败: {}", toolName, e);
            return "错误: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具实现 — 导航
    // ═══════════════════════════════════════════════════════════════════════════

    private String doNavigate(Map<String, Object> args) {
        String url = str(args, "url");
        if (url == null || url.isEmpty()) return "错误: 缺少参数 url";
        ensureBrowser();
        clearNetworkCache();
        clearConsoleCache();
        page.navigate(url, new Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD));
        return "导航成功: " + page.url() + "\n标题: " + page.title() + "\n\n" + buildSnapshotText(null, null);
    }

    private String doNavigateBack() {
        ensurePage().goBack(new Page.GoBackOptions().setWaitUntil(WaitUntilState.LOAD));
        return "后退成功: " + page.url() + "\n标题: " + page.title() + "\n\n" + buildSnapshotText(null, null);
    }

    private String doNavigateForward() {
        ensurePage().goForward(new Page.GoForwardOptions().setWaitUntil(WaitUntilState.LOAD));
        return "前进成功: " + page.url() + "\n标题: " + page.title() + "\n\n" + buildSnapshotText(null, null);
    }

    private String doReload() {
        ensurePage().reload(new Page.ReloadOptions().setWaitUntil(WaitUntilState.LOAD));
        return "刷新成功: " + page.url() + "\n标题: " + page.title() + "\n\n" + buildSnapshotText(null, null);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具实现 — 交互（ref-based 定位）
    // ═══════════════════════════════════════════════════════════════════════════

    private String doClick(Map<String, Object> args) {
        String target = str(args, "target");
        if (target == null || target.isEmpty()) target = str(args, "selector");
        if (target == null || target.isEmpty()) return "错误: 缺少参数 target。请使用 browser_snapshot 获取可用元素的 ref。";

        boolean doubleClick = bool(args, "doubleClick");
        String button = str(args, "button", "left");
        Locator locator = resolveLocator(target);

        if (doubleClick) {
            Locator.DblclickOptions dblOpts = new Locator.DblclickOptions().setButton(mapMouseButton(button));
            applyModifiersDblclick(dblOpts, str(args, "modifiers"));
            locator.dblclick(dblOpts);
            return "双击成功: " + target + "\n\n" + buildSnapshotText(null, null);
        } else {
            Locator.ClickOptions opts = new Locator.ClickOptions().setButton(mapMouseButton(button));
            applyModifiers(opts, str(args, "modifiers"));
            locator.click(opts);
            return "点击成功: " + target + "\n\n" + buildSnapshotText(null, null);
        }
    }

    private String doHover(Map<String, Object> args) {
        String target = str(args, "target");
        if (target == null || target.isEmpty()) target = str(args, "selector");
        if (target == null || target.isEmpty()) return "错误: 缺少参数 target";

        Locator locator = resolveLocator(target);
        locator.hover();
        return "悬停成功: " + target + "\n\n" + buildSnapshotText(null, null);
    }

    private String doType(Map<String, Object> args) {
        // browser_type: target/element/text/submit/slowly
        // browser_fill (deprecated): selector/value
        String target = str(args, "target");
        String text = str(args, "text");

        // fallback: browser_fill 旧参数
        if (target == null || target.isEmpty()) target = str(args, "selector");
        if (text == null || text.isEmpty()) text = str(args, "value");
        if (target == null || target.isEmpty()) return "错误: 缺少参数 target";
        if (text == null || text.isEmpty()) return "错误: 缺少参数 text";

        boolean submit = bool(args, "submit");
        boolean slowly = bool(args, "slowly");
        Locator locator = resolveLocator(target);

        if (slowly) {
            locator.pressSequentially(text, new Locator.PressSequentiallyOptions().setTimeout(30000));
        } else {
            locator.fill(text, new Locator.FillOptions().setTimeout(30000));
        }

        if (submit) {
            locator.press("Enter");
            return "输入并提交成功: " + target + " = " + text + "\n\n" + buildSnapshotText(null, null);
        }
        return "输入成功: " + target + " = " + text;
    }

    private String doSelectOption(Map<String, Object> args) {
        String target = str(args, "target");
        if (target == null || target.isEmpty()) target = str(args, "selector");
        if (target == null || target.isEmpty()) return "错误: 缺少参数 target";

        // values: 数组或单个字符串
        Object valuesObj = args.get("values");
        String[] values;
        if (valuesObj instanceof List<?> list) {
            values = list.stream().map(Object::toString).toArray(String[]::new);
        } else if (valuesObj != null) {
            values = new String[]{valuesObj.toString()};
        } else {
            // fallback: 旧参数 value
            String v = str(args, "value");
            if (v == null || v.isEmpty()) return "错误: 缺少参数 values 或 value";
            values = new String[]{v};
        }

        Locator locator = resolveLocator(target);
        locator.selectOption(values);
        return "选择成功: " + target + " = " + Arrays.toString(values) + "\n\n" + buildSnapshotText(null, null);
    }

    private String doPressKey(Map<String, Object> args) {
        // browser_press_key: key (无 selector)
        // browser_press (deprecated): selector + key
        String key = str(args, "key");
        if (key == null || key.isEmpty()) return "错误: 缺少参数 key";

        String target = str(args, "target");
        if (target == null || target.isEmpty()) target = str(args, "selector");

        if (target != null && !target.isEmpty()) {
            Locator locator = resolveLocator(target);
            locator.press(key);
            return "按键成功: " + target + " [" + key + "]";
        } else {
            ensurePage().keyboard().press(key);
            if ("Enter".equalsIgnoreCase(key)) {
                return "按键成功: [Enter]\n\n" + buildSnapshotText(null, null);
            }
            return "按键成功: [" + key + "]";
        }
    }

    private String doDrag(Map<String, Object> args) {
        String startTarget = str(args, "startTarget");
        String endTarget = str(args, "endTarget");
        if (startTarget == null || startTarget.isEmpty()) return "错误: 缺少参数 startTarget";
        if (endTarget == null || endTarget.isEmpty()) return "错误: 缺少参数 endTarget";

        Locator start = resolveLocator(startTarget);
        Locator end = resolveLocator(endTarget);
        start.dragTo(end);
        return "拖拽成功: " + startTarget + " → " + endTarget + "\n\n" + buildSnapshotText(null, null);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具实现 — 等待
    // ═══════════════════════════════════════════════════════════════════════════

    private String doWaitFor(Map<String, Object> args) {
        Number time = num(args, "time");
        String text = str(args, "text");
        String textGone = str(args, "textGone");

        if (time == null && text == null && textGone == null) {
            return "错误: 至少需要提供 time, text, 或 textGone 参数之一";
        }

        ensureBrowser();
        if (time != null) {
            long ms = Math.min(30000, time.longValue() * 1000);
            page.waitForTimeout(ms);
            return "等待 " + time + " 秒完成";
        }
        if (text != null) {
            page.getByText(text).first().waitFor(new Locator.WaitForOptions().setTimeout(30000));
            return "文本已出现: " + text + "\n\n" + buildSnapshotText(null, null);
        }
        if (textGone != null) {
            try {
                page.getByText(textGone).first().waitFor(
                        new Locator.WaitForOptions().setTimeout(30000).setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
            } catch (TimeoutError e) {
                // 如果文本已经消失，不算错误
            }
            return "文本已消失: " + textGone + "\n\n" + buildSnapshotText(null, null);
        }
        return "等待完成";
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具实现 — 读取
    // ═══════════════════════════════════════════════════════════════════════════

    private String doSnapshot(Map<String, Object> args) {
        ensureBrowser();
        Number depth = num(args, "depth");
        Boolean boxes = boolOrNull(args, "boxes");
        String target = str(args, "target");

        if (target != null && !target.isEmpty()) {
            // 聚焦特定元素的 snapshot
            try {
                Locator loc = resolveLocator(target);
                String name = loc.textContent();
                return "元素 " + target + " 的内容:\n" + name;
            } catch (Exception e) {
                return "错误: 无法定位元素 " + target + ": " + e.getMessage();
            }
        }

        return buildSnapshotText(depth != null ? depth.intValue() : null, boxes);
    }

    private String doScreenshot(Map<String, Object> args) {
        ensureBrowser();
        String type = str(args, "type", "png");
        boolean fullPage = bool(args, "fullPage");
        String target = str(args, "target");

        if (target != null && !target.isEmpty()) {
            Locator loc = resolveLocator(target);
            Locator.ScreenshotOptions locOpts = new Locator.ScreenshotOptions()
                    .setType("jpeg".equalsIgnoreCase(type) ? ScreenshotType.JPEG : ScreenshotType.PNG);
            byte[] bytes = loc.screenshot(locOpts);
            String base64 = Base64.getEncoder().encodeToString(bytes);
            return "元素截图成功 (base64):\n" + base64;
        }

        Page.ScreenshotOptions opts = new Page.ScreenshotOptions()
                .setType("jpeg".equalsIgnoreCase(type) ? ScreenshotType.JPEG : ScreenshotType.PNG);
        if (fullPage) {
            opts.setFullPage(true);
        }
        byte[] bytes = page.screenshot(opts);
        String base64 = Base64.getEncoder().encodeToString(bytes);
        return "截图成功 (base64):\n" + base64;
    }

    private String doPdf() {
        ensureBrowser();
        byte[] bytes = page.pdf(new Page.PdfOptions());
        String base64 = Base64.getEncoder().encodeToString(bytes);
        return "PDF 生成成功 (base64):\n" + base64;
    }

    @SuppressWarnings("unchecked")
    private String doEvaluate(Map<String, Object> args) {
        ensureBrowser();
        String function = str(args, "function");
        if (function == null || function.isEmpty()) return "错误: 缺少参数 function";
        String target = str(args, "target");

        try {
            Object result;
            if (target != null && !target.isEmpty()) {
                Locator loc = resolveLocator(target);
                result = loc.evaluate(function);
            } else {
                result = page.evaluate(function);
            }
            return "执行结果:\n" + (result != null ? result.toString() : "null");
        } catch (Exception e) {
            return "JavaScript 执行错误: " + e.getMessage();
        }
    }

    private String doConsoleMessages(Map<String, Object> args) {
        ensureBrowser();
        String level = str(args, "level", "info");

        List<String> filtered = new ArrayList<>();
        for (String msg : consoleMessages) {
            boolean include = switch (level.toLowerCase()) {
                case "error" -> msg.contains("[error]");
                case "warning" -> msg.contains("[error]") || msg.contains("[warning]");
                case "debug" -> true;
                default -> !msg.contains("[debug]"); // info: exclude debug
            };
            if (include) filtered.add(msg);
        }

        int total = consoleMessages.size();
        StringBuilder sb = new StringBuilder();
        sb.append("控制台消息总数: ").append(total);
        if (filtered.size() != total) {
            sb.append(" (显示 ").append(filtered.size()).append(" 条, level=").append(level).append(")");
        }
        sb.append("\n");
        for (int i = 0; i < filtered.size(); i++) {
            sb.append(i + 1).append(". ").append(filtered.get(i)).append("\n");
        }
        if (filtered.isEmpty()) sb.append("(无消息)\n");
        return sb.toString();
    }

    private String doNetworkRequests(Map<String, Object> args) {
        ensureBrowser();
        boolean includeStatic = bool(args, "static");
        String filter = str(args, "filter");

        Pattern pattern = null;
        if (filter != null && !filter.isEmpty()) {
            try {
                pattern = Pattern.compile(filter);
            } catch (PatternSyntaxException e) {
                return "错误: 无效的正则表达式 filter: " + e.getMessage();
            }
        }

        List<RequestInfo> filtered = new ArrayList<>();
        int hiddenStatic = 0;
        for (RequestInfo ri : networkRequests) {
            if (!includeStatic && isStaticResource(ri)) {
                hiddenStatic++;
                continue;
            }
            if (pattern != null) {
                if (!pattern.matcher(ri.url).find()) continue;
            }
            filtered.add(ri);
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < filtered.size(); i++) {
            RequestInfo ri = filtered.get(i);
            sb.append(i + 1).append(". [").append(ri.method).append("] ").append(ri.url);
            if (ri.status > 0) {
                sb.append(" => [").append(ri.status).append("] ").append(ri.statusText);
            } else if (ri.failureText != null) {
                sb.append(" => [FAILED] ").append(ri.failureText);
            }
            sb.append("\n");
        }
        if (hiddenStatic > 0) {
            sb.append("\n注: ").append(hiddenStatic).append(" 个静态资源未显示。使用 static=true 参数以查看全部。\n");
        }
        if (filtered.isEmpty()) sb.append("(无匹配的网络请求)\n");
        return sb.toString();
    }

    private boolean isStaticResource(RequestInfo ri) {
        return ri.status > 0 && ri.status < 400 && (
                "image".equals(ri.resourceType) || "stylesheet".equals(ri.resourceType) ||
                "script".equals(ri.resourceType) || "font".equals(ri.resourceType) ||
                "media".equals(ri.resourceType));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 工具实现 — 工具类
    // ═══════════════════════════════════════════════════════════════════════════

    private String doResize(Map<String, Object> args) {
        Number width = num(args, "width");
        Number height = num(args, "height");
        if (width == null || height == null) return "错误: 缺少参数 width 或 height";

        ensurePage().setViewportSize(width.intValue(), height.intValue());
        return "视口已调整为: " + width + "×" + height;
    }

    private String doTabs(Map<String, Object> args) {
        ensureBrowser();
        String action = str(args, "action");
        if (action == null || action.isEmpty()) return "错误: 缺少参数 action (list, new, close, select)";

        return switch (action.toLowerCase()) {
            case "list" -> listTabs();
            case "new" -> newTab(args);
            case "close" -> closeTab(args);
            case "select" -> selectTab(args);
            default -> "错误: 未知 action: " + action + "。支持: list, new, close, select";
        };
    }

    private String listTabs() {
        // 同步 allPages 和实际 context.pages()
        List<Page> actualPages = context.pages();
        allPages.clear();
        allPages.addAll(actualPages);
        if (!allPages.contains(page) && !allPages.isEmpty()) {
            page = allPages.get(0);
            activePageIndex = 0;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("标签页列表:\n");
        for (int i = 0; i < allPages.size(); i++) {
            try {
                String marker = (i == activePageIndex) ? " *" : "  ";
                sb.append("[").append(i).append("]").append(marker).append(" ").append(allPages.get(i).url());
                sb.append(" — ").append(allPages.get(i).title()).append("\n");
            } catch (Exception e) {
                sb.append("[").append(i).append("] (已关闭)\n");
            }
        }
        if (allPages.isEmpty()) sb.append("(无标签页)\n");
        return sb.toString();
    }

    private String newTab(Map<String, Object> args) {
        String url = str(args, "url");
        Page newPage = context.newPage();
        newPage.setDefaultTimeout(30000);
        allPages.add(newPage);
        activePageIndex = allPages.size() - 1;
        page = newPage;
        setupConsoleListener(newPage);
        setupNetworkListeners(newPage);

        if (url != null && !url.isEmpty()) {
            newPage.navigate(url, new Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD));
            return "新建标签页: " + newPage.url() + "\n" + buildSnapshotText(null, null);
        }
        return "新建空白标签页 (索引: " + activePageIndex + ")";
    }

    private String closeTab(Map<String, Object> args) {
        Number index = num(args, "index");
        int idx = index != null ? index.intValue() : activePageIndex;

        if (idx < 0 || idx >= allPages.size()) {
            return "错误: 无效的标签页索引: " + idx + "。可用范围: 0-" + (allPages.size() - 1);
        }

        Page toClose = allPages.remove(idx);
        try { toClose.close(); } catch (Exception ignored) {}

        if (allPages.isEmpty()) {
            page = null;
            activePageIndex = -1;
            return "标签页已关闭，无剩余标签页";
        }

        if (idx <= activePageIndex) activePageIndex = Math.max(0, activePageIndex - 1);
        page = allPages.get(activePageIndex);
        return "标签页 " + idx + " 已关闭。当前活跃: [" + activePageIndex + "] " + page.url();
    }

    private String selectTab(Map<String, Object> args) {
        Number index = num(args, "index");
        if (index == null) return "错误: select 操作需要 index 参数";

        int idx = index.intValue();
        if (idx < 0 || idx >= allPages.size()) {
            return "错误: 无效的标签页索引: " + idx;
        }

        activePageIndex = idx;
        page = allPages.get(idx);
        page.bringToFront();
        return "已切换到标签页 [" + idx + "]: " + page.url() + "\n" + buildSnapshotText(null, null);
    }

    private String doClose() {
        close();
        return "浏览器已关闭";
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // 辅助方法
    // ═══════════════════════════════════════════════════════════════════════════

    private void clearNetworkCache() {
        networkRequests.clear();
    }

    private void clearConsoleCache() {
        consoleMessages.clear();
    }

    private static String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v == null ? null : v.toString();
    }

    private static String str(Map<String, Object> args, String key, String defaultValue) {
        String v = str(args, key);
        return v != null ? v : defaultValue;
    }

    private static boolean bool(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return s.equalsIgnoreCase("true");
        return false;
    }

    private static Boolean boolOrNull(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) {
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return null;
    }

    private static Number num(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v instanceof Number n) return n;
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private static com.microsoft.playwright.options.MouseButton mapMouseButton(String name) {
        if (name == null) return com.microsoft.playwright.options.MouseButton.LEFT;
        return switch (name.toLowerCase()) {
            case "right" -> com.microsoft.playwright.options.MouseButton.RIGHT;
            case "middle" -> com.microsoft.playwright.options.MouseButton.MIDDLE;
            default -> com.microsoft.playwright.options.MouseButton.LEFT;
        };
    }

    private static void applyModifiers(Locator.ClickOptions opts, String modifiersStr) {
        if (modifiersStr == null || modifiersStr.isEmpty()) return;
        List<com.microsoft.playwright.options.KeyboardModifier> km = parseModifiers(modifiersStr);
        if (!km.isEmpty()) {
            opts.setModifiers(km);
        }
    }

    private static void applyModifiersDblclick(Locator.DblclickOptions opts, String modifiersStr) {
        if (modifiersStr == null || modifiersStr.isEmpty()) return;
        List<com.microsoft.playwright.options.KeyboardModifier> km = parseModifiers(modifiersStr);
        if (!km.isEmpty()) {
            opts.setModifiers(km);
        }
    }

    private static List<com.microsoft.playwright.options.KeyboardModifier> parseModifiers(String modifiersStr) {
        List<String> modifiers = new ArrayList<>();
        if (modifiersStr.startsWith("[")) {
            try {
                @SuppressWarnings("unchecked")
                List<String> list = MAPPER.readValue(modifiersStr, List.class);
                modifiers.addAll(list);
            } catch (Exception ignored) {}
        } else {
            modifiers.add(modifiersStr);
        }
        List<com.microsoft.playwright.options.KeyboardModifier> km = new ArrayList<>();
        for (String m : modifiers) {
            try {
                km.add(com.microsoft.playwright.options.KeyboardModifier.valueOf(m.toUpperCase()));
            } catch (IllegalArgumentException ignored) {}
        }
        return km;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // McpTool 构造器 / Schema 工厂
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

    private static McpSchema.JsonSchema schemaOne(String prop, String type, String desc, boolean required) {
        return schema(prop, type, desc, required);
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

    /**
     * 构建 element + target 定位 schema（对齐官方 elementSchema）
     */
    private SchemaBuilder schemaElementTarget(String elementKey, String elementDesc,
                                              String targetKey, String targetDesc, boolean targetRequired) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(elementKey, propMap("string", elementDesc));
        props.put(targetKey, propMap("string", targetDesc));
        List<String> req = new ArrayList<>();
        req.add(targetKey);
        return new SchemaBuilder(props, req);
    }

    private static class SchemaBuilder {
        final Map<String, Object> props;
        final List<String> required;
        final Map<String, Object> extras = new LinkedHashMap<>();

        SchemaBuilder(Map<String, Object> props, List<String> required) {
            this.props = props;
            this.required = required;
        }

        SchemaBuilder withExtra(String name, String type, String desc, boolean req) {
            extras.put(name, propMap(type, desc));
            if (req) required.add(name);
            return this;
        }

        McpSchema.JsonSchema build() {
            Map<String, Object> allProps = new LinkedHashMap<>(props);
            allProps.putAll(extras);
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", "object");
            map.put("properties", allProps);
            if (!required.isEmpty()) map.put("required", required);
            return toSchema(map);
        }
    }

    private McpSchema.JsonSchema schemaType() {
        SchemaBuilder b = schemaElementTarget("element", "人类可读的元素描述", "target", "来自快照的 ref 或 CSS selector", true);
        b.withExtra("text", "string", "要输入的文本", true);
        b.withExtra("submit", "boolean", "是否按 Enter 提交", false);
        b.withExtra("slowly", "boolean", "是否逐字符输入（触发键盘事件）", false);
        return b.build();
    }

    private McpSchema.JsonSchema schemaSelectOption() {
        SchemaBuilder b = schemaElementTarget("element", "人类可读的元素描述", "target", "来自快照的 ref 或 CSS selector", true);
        b.withExtra("values", "array", "要选择的值数组（如 [\"option1\", \"option2\"]）", true);
        return b.build();
    }

    private McpSchema.JsonSchema schemaDrag() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("startTarget", propMap("string", "起始元素的 ref 或 CSS selector"));
        props.put("endTarget", propMap("string", "目标元素的 ref 或 CSS selector"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("startTarget", "endTarget"));
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaSnapshot() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("target", propMap("string", "可选，聚焦特定元素 ref"));
        props.put("depth", propMap("number", "可选，限制 accessibility tree 深度"));
        props.put("boxes", propMap("boolean", "可选，是否包含元素 bounding box 坐标"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaScreenshot() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("type", propMap("string", "图片格式: png 或 jpeg (默认 png)"));
        props.put("fullPage", propMap("boolean", "是否截取完整页面 (默认 false)"));
        props.put("target", propMap("string", "可选，指定元素 ref 来截取特定元素"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaEvaluate() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("function", propMap("string", "要执行的 JavaScript 表达式，如 () => document.title 或 (element) => element.innerText"));
        props.put("target", propMap("string", "可选，在特定元素上执行（函数签名变为 (element) => {}）"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("function"));
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaConsoleMessages() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("level", propMap("string", "消息级别: error, warning, info, debug (默认 info)"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaNetworkRequests() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("static", propMap("boolean", "是否包含静态资源（图片、CSS、JS、字体等），默认 false"));
        props.put("filter", propMap("string", "可选，正则表达式过滤 URL（如 \"/api/.*user\"）"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaWaitFor() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("time", propMap("number", "等待时间（秒），最长 30 秒"));
        props.put("text", propMap("string", "等待文本内容出现"));
        props.put("textGone", propMap("string", "等待文本内容消失"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        return toSchema(map);
    }

    private McpSchema.JsonSchema schemaTabs() {
        Map<String, Object> props = new LinkedHashMap<>();
        Map<String, Object> actionProps = new LinkedHashMap<>();
        actionProps.put("type", "string");
        actionProps.put("description", "操作类型: list (列出), new (新建), close (关闭), select (切换)");
        actionProps.put("enum", List.of("list", "new", "close", "select"));
        props.put("action", actionProps);
        props.put("index", propMap("number", "标签页索引（close/select 时使用）"));
        props.put("url", propMap("string", "新建标签页的 URL（new 时使用）"));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "object");
        map.put("properties", props);
        map.put("required", List.of("action"));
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