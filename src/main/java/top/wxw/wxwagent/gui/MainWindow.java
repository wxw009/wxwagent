package top.wxw.wxwagent.gui;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;


import javafx.event.Event;
import javafx.geometry.Insets;

import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;

import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import lombok.extern.slf4j.Slf4j;
import netscape.javascript.JSObject;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import top.wxw.wxwagent.agent.Agent;
import top.wxw.wxwagent.agent.StreamingCallback;
import top.wxw.wxwagent.chat.ChatMessage;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.config.ModelConfig;
import top.wxw.wxwagent.mcp.McpClientManager;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 主窗口界面（JavaFX），提供类似 ChatGPT 的会话交互体验。
 * 左侧为会话列表，右侧为聊天记录和输入框。
 */
@Slf4j
public class MainWindow {

    private final Agent agent;
    private Config config;
    private final List<Session> sessions;
    private Session currentSession;

    private ListView<String> sessionListView;
    private WebView chatWebView;
    private WebEngine chatEngine;
    private TextArea inputField;
    private Button sendButton;
    private Button imageButton;
    private Menu modelMenu;
    private Label statusLabel;
    private McpClientManager mcpClientManager;
    private SplitPane splitPane;
    private StackPane leftRoot;
    private VBox leftExpanded;
    private VBox leftCollapsedPane;
    private boolean leftCollapsed = false;
    private static final int LEFT_EXPANDED_WIDTH = 200;
    private static final int LEFT_COLLAPSED_WIDTH = 44;

    private volatile boolean isWaiting = false;
    private boolean suppressSessionSelection = false;
    private final StringBuilder streamingContent = new StringBuilder();
    private Message currentStreamingMessage = null;
    private final List<Extension> mdExtensions = List.of(TablesExtension.create());
    private final Parser mdParser = Parser.builder().extensions(mdExtensions).build();
    private final HtmlRenderer mdRenderer = HtmlRenderer.builder().extensions(mdExtensions).build();

    private final List<File> pendingImages = new ArrayList<>();
    private FlowPane imagePreviewPanel;
    private final Set<Integer> expandedReasoningIndices = new HashSet<>();
    private final Set<String> expandedToolCallKeys = new HashSet<>();
    private final Timeline refreshTimeline = new Timeline(
            new KeyFrame(Duration.millis(30), e -> {
                if (currentStreamingMessage != null) {
                    updateStreamingChat();
                }
            })
    );

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    public MainWindow() {
        agent = new Agent();
        config = Config.load();
        sessions = new ArrayList<>();

        mcpClientManager = new McpClientManager();
        agent.setMcpClientManager(mcpClientManager);

        refreshTimeline.setCycleCount(Timeline.INDEFINITE);
    }

    /** 初始化 MCP 连接（应在后台线程调用，避免阻塞 UI）。 */
    public void initializeMcp() {
        mcpClientManager.connectAll(config.getMcpServers());
        Platform.runLater(this::updateStatusLabel);
    }

    /** 在指定的 Stage 上显示主窗口。 */
    public void show(Stage stage) {
        stage.setTitle("wxwagent - AI Agent");

        MenuBar menuBar = createMenuBar();

        // 左侧会话栏
        buildLeftPanel();

        // 右侧聊天区域
        Node rightPanel = buildRightPanel();

        splitPane = new SplitPane(leftRoot, rightPanel);
        splitPane.setDividerPositions(0.2);
        SplitPane.setResizableWithParent(leftRoot, false);

        BorderPane mainRoot = new BorderPane();
        mainRoot.setTop(menuBar);
        mainRoot.setCenter(splitPane);
        mainRoot.setPrefSize(1000, 700);

        Scene scene = new Scene(mainRoot);
        stage.setScene(scene);

        stage.setOnCloseRequest(e -> {
            if (mcpClientManager != null) {
                mcpClientManager.disconnectAll();
            }
        });

        stage.show();

        // 设置 divider 位置（stage 显示后布局才有效）
        Platform.runLater(() -> {
            splitPane.setDividerPositions((double) LEFT_EXPANDED_WIDTH / stage.getWidth());
        });

        updateStatusLabel();
        loadHistorySessions();
        createNewSession();
    }

    /** 创建顶部菜单栏。 */
    private MenuBar createMenuBar() {
        Menu fileMenu = new Menu("文件");
        MenuItem newSessionItem = new MenuItem("新建会话");
        newSessionItem.setOnAction(e -> createNewSession());
        MenuItem exitItem = new MenuItem("退出");
        exitItem.setOnAction(e -> Platform.exit());
        fileMenu.getItems().addAll(newSessionItem, new SeparatorMenuItem(), exitItem);

        Menu configMenu = new Menu("配置");
        MenuItem modelConfigItem = new MenuItem("模型配置");
        modelConfigItem.setOnAction(e -> showConfigDialog());
        MenuItem mcpConfigItem = new MenuItem("MCP 配置");
        mcpConfigItem.setOnAction(e -> showMcpConfigDialog());
        configMenu.getItems().addAll(modelConfigItem, new SeparatorMenuItem(), mcpConfigItem);

        modelMenu = new Menu("模型");
        refreshModelMenu();

        MenuBar menuBar = new MenuBar();
        menuBar.getMenus().addAll(fileMenu, configMenu, modelMenu);
        return menuBar;
    }

    /** 构建左侧会话栏。 */
    private void buildLeftPanel() {
        sessionListView = new ListView<>();
        sessionListView.setCellFactory(lv -> new SessionListCell());
        sessionListView.getSelectionModel().selectedIndexProperty().addListener((obs, oldIdx, newIdx) -> {
            if (suppressSessionSelection) return;
            int idx = newIdx != null ? newIdx.intValue() : -1;
            if (idx >= 0 && idx < sessions.size()) {
                switchSession(idx);
            }
        });

        // 展开视图
        Button collapseBtn = new Button("«");
        collapseBtn.setTooltip(new Tooltip("收起"));
        collapseBtn.setFocusTraversable(false);
        collapseBtn.setOnAction(e -> toggleLeftPanel());

        Button newSessionBtn = new Button("+ 新建会话");
        newSessionBtn.setFocusTraversable(false);
        newSessionBtn.setOnAction(e -> createNewSession());
        newSessionBtn.setMaxWidth(Double.MAX_VALUE);

        BorderPane topRow = new BorderPane();
        topRow.setCenter(newSessionBtn);
        topRow.setRight(collapseBtn);

        Label title = new Label("会话记录");
        title.setPadding(new Insets(12, 0, 4, 6));

        VBox topBar = new VBox(4);
        topBar.setPadding(new Insets(4));
        topBar.getChildren().addAll(topRow, title);

        leftExpanded = new VBox();
        leftExpanded.getChildren().addAll(topBar, sessionListView);
        VBox.setVgrow(sessionListView, Priority.ALWAYS);

        // 收起视图
        Button expandBtn = new Button("»");
        expandBtn.setTooltip(new Tooltip("展开会话栏"));
        expandBtn.setFocusTraversable(false);
        expandBtn.setOnAction(e -> toggleLeftPanel());

        Button newSessionIcon = new Button("+");
        newSessionIcon.setTooltip(new Tooltip("新建会话"));
        newSessionIcon.setFocusTraversable(false);
        newSessionIcon.setOnAction(e -> createNewSession());

        leftCollapsedPane = new VBox(8);
        leftCollapsedPane.setPadding(new Insets(8, 4, 8, 4));
        leftCollapsedPane.setAlignment(Pos.TOP_CENTER);
        leftCollapsedPane.setMinWidth(LEFT_COLLAPSED_WIDTH);
        leftCollapsedPane.setPrefWidth(LEFT_COLLAPSED_WIDTH);
        leftCollapsedPane.getChildren().addAll(expandBtn, newSessionIcon);

        leftRoot = new StackPane(leftExpanded, leftCollapsedPane);
        leftExpanded.setVisible(true);
        leftCollapsedPane.setVisible(false);
        leftCollapsedPane.setManaged(false);
    }

    /** 切换左侧会话栏展开/收起。 */
    private void toggleLeftPanel() {
        leftCollapsed = !leftCollapsed;
        leftExpanded.setVisible(!leftCollapsed);
        leftExpanded.setManaged(!leftCollapsed);
        leftCollapsedPane.setVisible(leftCollapsed);
        leftCollapsedPane.setManaged(leftCollapsed);
        double width = leftCollapsed ? LEFT_COLLAPSED_WIDTH : LEFT_EXPANDED_WIDTH;
        splitPane.setDividerPositions(width / (splitPane.getWidth() > 0 ? splitPane.getWidth() : 1000));
    }

    /** 创建右侧聊天面板。 */
    private Node buildRightPanel() {
        chatWebView = new WebView();
        chatEngine = chatWebView.getEngine();
        chatEngine.setJavaScriptEnabled(true);
        chatEngine.setUserStyleSheetLocation(null);

        // 注册 JS 桥接
        JSBridge bridge = new JSBridge();
        chatEngine.getLoadWorker().stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == javafx.concurrent.Worker.State.SUCCEEDED) {
                JSObject win = (JSObject) chatEngine.executeScript("window");
                win.setMember("bridge", bridge);
            }
        });

        inputField = new TextArea();
        inputField.setFont(Font.font("Monospaced", 14));
        inputField.setWrapText(true);
        inputField.setPrefRowCount(3);
        inputField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                if (e.isShiftDown()) {
                    inputField.insertText(inputField.getCaretPosition(), "\n");
                    e.consume();
                } else if (!isWaiting && (!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty())) {
                    sendMessage();
                    e.consume();
                }
            }
            if ((e.isControlDown() || e.isMetaDown()) && e.getCode() == KeyCode.V) {
                if (pasteImageFromClipboard()) {
                    e.consume();
                }
            }
        });

        sendButton = new Button("发送");
        sendButton.setDisable(true);
        sendButton.setOnAction(e -> {
            if (isWaiting) {
                agent.cancel();
                currentStreamingMessage = null;
                streamingContent.setLength(0);
                refreshTimeline.stop();
                resetSendButton();
            } else if (!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty()) {
                sendMessage();
            }
        });

        inputField.textProperty().addListener((obs, oldVal, newVal) -> {
            if (!isWaiting) {
                sendButton.setDisable(newVal.trim().isEmpty() && pendingImages.isEmpty());
            }
        });

        imageButton = new Button("📎");
        imageButton.setTooltip(new Tooltip("选择图片"));
        imageButton.setFocusTraversable(false);
        imageButton.setOnAction(e -> chooseImages());

        statusLabel = new Label("当前模型: (未设置)");
        statusLabel.setFont(Font.font("Monospaced", 14));
        statusLabel.setPadding(new Insets(5, 10, 0, 10));
        statusLabel.setTextFill(Color.DARKGRAY);

        imagePreviewPanel = new FlowPane(4, 4);
        imagePreviewPanel.setPadding(new Insets(4, 0, 0, 0));
        imagePreviewPanel.setVisible(false);
        imagePreviewPanel.setManaged(false);

        HBox inputRow = new HBox(5);
        inputRow.setPadding(new Insets(10));
        inputRow.getChildren().addAll(imageButton, inputField, sendButton);
        HBox.setHgrow(inputField, Priority.ALWAYS);

        VBox inputWrapper = new VBox();
        inputWrapper.getChildren().addAll(imagePreviewPanel, inputRow);

        VBox bottomPanel = new VBox();
        bottomPanel.getChildren().addAll(statusLabel, inputWrapper);

        BorderPane rightPanel = new BorderPane();
        rightPanel.setCenter(chatWebView);
        rightPanel.setBottom(bottomPanel);

        return rightPanel;
    }

    /** 从磁盘加载所有历史会话。 */
    private void loadHistorySessions() {
        List<Session> history = SessionStorage.loadAll();
        for (Session s : history) {
            sessions.add(s);
            sessionListView.getItems().add(s.getName());
        }
    }

    /** 创建新会话。 */
    private void createNewSession() {
        if (currentSession != null && !hasUserOrAgentMessage(currentSession)) {
            showAlert(Alert.AlertType.INFORMATION, "提示", "已经是新会话");
            return;
        }
        currentSession = new Session("新会话");
        sessionListView.getSelectionModel().clearSelection();
        refreshChat();

        appendSystemMessage("欢迎使用 wxwagent!").setSendToLlm(false);
        appendSystemMessage("在底部输入框输入你的需求，点击发送开始会话。").setSendToLlm(false);
    }

    private boolean hasUserOrAgentMessage(Session session) {
        for (Message msg : session.getMessages()) {
            if (msg.getRole() == MessageRole.USER || msg.getRole() == MessageRole.AGENT) {
                return true;
            }
        }
        return false;
    }

    private boolean nameExists(String name) {
        for (Session s : sessions) {
            if (s.getName().equals(name)) return true;
        }
        return false;
    }

    private void maybeGenerateSessionName() {
        if (currentSession == null) return;
        String currentName = currentSession.getName();
        if (!currentName.startsWith("新会话")) return;

        String userInput = null;
        String agentReply = null;
        for (Message msg : currentSession.getMessages()) {
            if (msg.getRole() == MessageRole.USER && userInput == null) userInput = msg.getContent();
            if (msg.getRole() == MessageRole.AGENT && agentReply == null) agentReply = msg.getContent();
        }
        if (userInput == null || agentReply == null) return;

        ModelConfig modelConfig = config.getActiveModelConfig();
        if (modelConfig == null) return;

        String truncatedUser = userInput.length() > 200 ? userInput.substring(0, 200) : userInput;
        String truncatedAgent = agentReply.length() > 200 ? agentReply.substring(0, 200) : agentReply;

        agent.generateTitle(truncatedUser, truncatedAgent, modelConfig, title -> {
            if (title == null || title.isEmpty()) return;
            String newName = title.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (newName.isEmpty()) return;
            if (nameExists(newName)) {
                newName = newName + " " + (System.currentTimeMillis() % 10000);
            }
            int idx = sessions.indexOf(currentSession);
            if (idx >= 0) {
                currentSession.setName(newName);
                final String finalName = newName;
                final int finalIdx = idx;
                Platform.runLater(() -> {
                    sessionListView.getItems().set(finalIdx, finalName);
                    SessionStorage.save(currentSession);
                });
            }
        });
    }

    private void switchSession(int index) {
        currentSession = sessions.get(index);
        refreshChat();
    }

    /** 刷新 WebView 聊天显示。 */
    private void refreshChat() {
        StringBuilder html = new StringBuilder("""
                <!DOCTYPE html><html><head><meta charset="UTF-8"><style>
                body {
                  font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', 'Microsoft YaHei', sans-serif;
                  font-size: 15px; margin: 12px; line-height: 1.65; color: #1a1a1a;
                }
                h1 { font-size: 1.4em; font-weight: 700; margin: 16px 0 8px; border-bottom: 1px solid #e8e8e8; padding-bottom: 6px; }
                h2 { font-size: 1.25em; font-weight: 700; margin: 14px 0 6px; }
                h3 { font-size: 1.1em; font-weight: 700; margin: 12px 0 6px; }
                h4 { font-size: 1.05em; font-weight: 700; margin: 10px 0 4px; }
                p { margin: 6px 0; }
                ul, ol { margin: 6px 0; padding-left: 24px; }
                li { margin: 3px 0; }
                a { color: #0969da; text-decoration: none; }
                a:hover { text-decoration: underline; }
                pre {
                  font-family: 'Cascadia Code', 'JetBrains Mono', 'Fira Code', 'Consolas', monospace;
                  font-size: 13px; background: #f6f8fa; padding: 12px; border-radius: 6px;
                  margin: 8px 0; overflow-x: auto; line-height: 1.5;
                }
                code {
                  font-family: 'Cascadia Code', 'JetBrains Mono', 'Fira Code', 'Consolas', monospace;
                  font-size: 0.9em; background: #f0f0f0; padding: 2px 6px; border-radius: 4px;
                }
                pre code { background: none; padding: 0; border-radius: 0; font-size: inherit; }
                blockquote {
                  border-left: 4px solid #d0d7de; margin: 8px 0; padding: 4px 16px;
                  color: #57606a; background: #f8f9fa; border-radius: 0 4px 4px 0;
                }
                table { border-collapse: collapse; margin: 8px 0; width: 100%; }
                th, td { border: 1px solid #d0d7de; padding: 8px 12px; text-align: left; }
                th { background: #f6f8fa; font-weight: 600; }
                tr:nth-child(even) { background: #fafbfc; }
                hr { border: none; border-top: 1px solid #d0d7de; margin: 16px 0; }
                strong { font-weight: 600; }
                img.emoji { height: 1.2em; width: 1.2em; margin: 0 0.05em 0 0.1em; vertical-align: -0.2em; }
                .reasoning-link, .tool-link { cursor: pointer; text-decoration: none; }
                .reasoning-link:hover { text-decoration: underline; }
                .tool-link:hover { text-decoration: underline; }
                #scroll-btn { position:fixed; right:16px; bottom:16px; width:36px; height:36px;
                  background:#4caf50; color:#fff; border-radius:50%; display:none;
                  align-items:center; justify-content:center; cursor:pointer;
                  font-size:18px; box-shadow:0 2px 8px rgba(0,0,0,.2); z-index:99; }
                #scroll-btn:hover { background:#388e3c; }
                </style></head><body>
                <div id="scroll-btn" onclick="scrollToBottom()">&#9660;</div>""");
        List<Message> msgs = currentSession != null ? currentSession.getMessages() : List.of();
        for (int i = 0; i < msgs.size(); i++) {
            Message msg = msgs.get(i);
            String time = msg.getTime() != null ? msg.getTime() : LocalDateTime.now().format(TIME_FORMATTER);
            html.append(buildMessageHtml(msg, time, i));
        }
        html.append("""
                <script>
                var scrollPinned=true,scrollDebounce=0;
                function scrollToBottom(){ window.scrollTo({top:document.body.scrollHeight,behavior:'instant'}); scrollPinned=true; document.getElementById('scroll-btn').style.display='none'; }
                window.addEventListener('scroll',function(){var atBottom=(window.innerHeight+window.scrollY)>=document.body.scrollHeight-30;if(atBottom&&Date.now()-scrollDebounce>300){scrollPinned=true;document.getElementById('scroll-btn').style.display='none';}else if(!atBottom){scrollPinned=false;scrollDebounce=Date.now();document.getElementById('scroll-btn').style.display='flex';}},{passive:true});
                document.addEventListener('wheel',function(e){if(Math.abs(e.deltaY)>Math.abs(e.deltaX)){e.preventDefault();window.scrollBy({top:e.deltaY*2,behavior:'smooth'})}},{passive:false});
                scrollToBottom();
                </script></body></html>""");
        chatEngine.loadContent(html.toString());
    }

    /** 流式输出时增量更新最后一条消息，保持滚动状态。 */
    private void updateStreamingChat() {
        if (currentStreamingMessage == null) return;
        List<Message> msgs = currentSession.getMessages();
        int idx = msgs.indexOf(currentStreamingMessage);
        if (idx < 0) return;
        String time = currentStreamingMessage.getTime() != null
                ? currentStreamingMessage.getTime()
                : LocalDateTime.now().format(TIME_FORMATTER);
        String html = buildAgentMessageHtml(currentStreamingMessage, time, idx);
        String escaped = escapeForJs(html);
        Boolean pinned = (Boolean) chatEngine.executeScript("scrollPinned");
        if (pinned != null && pinned) {
            chatEngine.executeScript(
                "document.getElementById('streaming-msg').outerHTML='" + escaped + "';" +
                "window.scrollTo(0,document.body.scrollHeight);");
        } else {
            chatEngine.executeScript(
                "document.getElementById('streaming-msg').outerHTML='" + escaped + "';");
        }
    }

    /** 转义字符串用于 JavaScript 单引号字符串字面量。 */
    private static String escapeForJs(String s) {
        return s.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    private static final Path EMOJI_SVG_DIR = Paths.get("vendor/twemoji-svg").toAbsolutePath();
    private static final Map<String, String> emojiDataUriCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** 从本地 SVG 文件加载 emoji data URI，首次加载后缓存。 */
    private static String getEmojiDataUri(String codepoint) {
        return emojiDataUriCache.computeIfAbsent(codepoint, cp -> {
            try {
                byte[] bytes = Files.readAllBytes(EMOJI_SVG_DIR.resolve(cp + ".svg"));
                return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(bytes);
            } catch (IOException e) {
                return "";
            }
        });
    }

    /** 将文本中的 emoji 字符替换为 Twemoji &lt;img&gt; 标签（内嵌 data URI）。 */
    static String replaceEmojiInText(String text) {
        if (text == null || text.isEmpty()) return text;
        StringBuilder out = new StringBuilder();
        int len = text.length();
        for (int i = 0; i < len; i++) {
            int cp = text.codePointAt(i);
            if (isEmojiCodePoint(cp)) {
                int start = i;
                i += Character.charCount(cp) - 1;
                while (i + 1 < len) {
                    int nextCp = text.codePointAt(i + 1);
                    if (nextCp >= 0xFE00 && nextCp <= 0xFE0F) {
                        i++;
                        i += Character.charCount(nextCp) - 1;
                    } else {
                        break;
                    }
                }
                String emoji = text.substring(start, i + 1);
                String codepoint = Integer.toHexString(emoji.codePointAt(0));
                String dataUri = getEmojiDataUri(codepoint);
                if (!dataUri.isEmpty()) {
                    out.append("<img class=\"emoji\" draggable=\"false\" src=\"").append(dataUri)
                            .append("\" alt=\"").append(emoji).append("\">");
                } else {
                    out.append(emoji);
                }
            } else {
                out.appendCodePoint(cp);
                i += Character.charCount(cp) - 1;
            }
        }
        return out.toString();
    }

    private static boolean isEmojiCodePoint(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FFFF)
                || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2300 && cp <= 0x23FF)
                || (cp >= 0x2B00 && cp <= 0x2BFF)
                || (cp >= 0x25AA && cp <= 0x25AB)
                || cp == 0x25B6 || cp == 0x25C0
                || (cp >= 0x25FB && cp <= 0x25FE)
                || (cp >= 0x2934 && cp <= 0x2935)
                || cp == 0xA9 || cp == 0xAE
                || cp == 0x2122 || cp == 0x2139
                || cp == 0x24C2
                || cp == 0x3030 || cp == 0x303D
                || cp == 0x3297 || cp == 0x3299;
    }

    /** 发送用户消息。 */
    private void sendMessage() {
        String input = inputField.getText().trim();
        if (input.isEmpty() && pendingImages.isEmpty()) return;

        inputField.clear();
        inputField.setDisable(true);
        sendButton.setText("中止");
        sendButton.setDisable(false);
        isWaiting = true;

        String time = LocalDateTime.now().format(TIME_FORMATTER);

        List<String> imagePaths = new ArrayList<>();
        for (File img : pendingImages) {
            String stored = copyImageToStorage(img);
            if (stored != null) imagePaths.add(stored);
        }
        pendingImages.clear();
        refreshImagePreview();

        if (currentSession.getFileId() == null) {
            sessions.add(0, currentSession);
            sessionListView.getItems().add(0, currentSession.getName());
            sessionListView.getSelectionModel().select(0);
        }

        Message userMsg = new Message(MessageRole.USER, input, time, imagePaths);
        currentSession.addMessage(userMsg);
        refreshChat();
        SessionStorage.save(currentSession);

        ModelConfig modelConfig = config.getActiveModelConfig();
        List<ChatMessage> chatHistory = currentSession.getMessages().stream()
                .filter(Message::isSendToLlm)
                .map(m -> {
                    ChatMessage cm = new ChatMessage(toApiRole(m.getRole()), m.getContent());
                    cm.setReasoningContent(m.getReasoningContent());
                    cm.setImagePaths(m.getImagePaths());
                    return cm;
                })
                .toList();

        agent.process(input, imagePaths, chatHistory, modelConfig, new StreamingCallback() {
            private final String respTime = LocalDateTime.now().format(TIME_FORMATTER);
            private final StringBuilder reasoningBuilder = new StringBuilder();
            private boolean first = true;
            private boolean reasoningAutoExpanded = false;
            private boolean contentStarted = false;

            @Override
            public void onChunk(String chunk) {
                Platform.runLater(() -> {
                    first = false;
                    contentStarted = true;
                    streamingContent.append(chunk);
                    if (currentStreamingMessage == null) {
                        currentStreamingMessage = new Message(MessageRole.AGENT, streamingContent.toString(), respTime);
                        if (reasoningBuilder.length() > 0) {
                            currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        }
                        currentSession.addMessage(currentStreamingMessage);
                        refreshChat();
                        refreshTimeline.play();
                    } else {
                        if (reasoningAutoExpanded) {
                            int idx = currentSession.getMessages().indexOf(currentStreamingMessage);
                            if (idx >= 0) expandedReasoningIndices.remove(idx);
                            reasoningAutoExpanded = false;
                        }
                        currentStreamingMessage.setContent(streamingContent.toString());
                    }
                });
            }

            @Override
            public void onReasoningContent(String content) {
                Platform.runLater(() -> {
                    first = false;
                    reasoningBuilder.append(content);
                    if (currentStreamingMessage == null) {
                        currentStreamingMessage = new Message(MessageRole.AGENT, "", respTime);
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        currentSession.addMessage(currentStreamingMessage);
                        int idx = currentSession.getMessages().size() - 1;
                        expandedReasoningIndices.add(idx);
                        reasoningAutoExpanded = true;
                        refreshChat();
                        refreshTimeline.play();
                    } else if (!contentStarted && !reasoningAutoExpanded && reasoningBuilder.length() > 0) {
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        int idx = currentSession.getMessages().indexOf(currentStreamingMessage);
                        if (idx >= 0) {
                            expandedReasoningIndices.add(idx);
                            reasoningAutoExpanded = true;
                        }
                    } else {
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                    }
                });
            }

            @Override
            public void onToolCall(String toolName, String args, String result, boolean isError) {
                Platform.runLater(() -> {
                    if (currentStreamingMessage == null) {
                        currentStreamingMessage = new Message(MessageRole.AGENT, "", respTime);
                        currentSession.addMessage(currentStreamingMessage);
                    }
                    currentStreamingMessage.getToolCalls().add(
                            new ToolCallInfo(toolName, args, result, isError));
                    refreshChat();
                });
            }

            @Override
            public boolean onToolApprovalRequired(String toolName, Map<String, Object> args) {
                try {
                    AtomicBoolean approved = new AtomicBoolean(false);
                    java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> {
                        StringBuilder argsStr = new StringBuilder();
                        if (args != null) {
                            for (Map.Entry<String, Object> e : args.entrySet()) {
                                String val = String.valueOf(e.getValue());
                                if (val.length() > 200) val = val.substring(0, 200) + "...";
                                argsStr.append("  ").append(e.getKey()).append(": ").append(val).append("\n");
                            }
                        }
                        String message = "工具 \"" + toolName + "\" 请求执行，是否允许？\n\n参数:\n" + argsStr;
                        Alert alert = new Alert(Alert.AlertType.WARNING, message, ButtonType.YES, ButtonType.NO);
                        alert.setTitle("工具执行审批 - " + toolName);
                        alert.setHeaderText(null);
                        alert.initOwner(sendButton.getScene().getWindow());
                        alert.showAndWait().ifPresent(r -> approved.set(r == ButtonType.YES));
                    }, (Void) null);
                    Platform.runLater(task);
                    task.get();
                    return approved.get();
                } catch (Exception e) {
                    log.warn("审批弹窗失败，默认拒绝: {}", e.getMessage());
                    return false;
                }
            }

            @Override
            public void onComplete() {
                Platform.runLater(() -> {
                    refreshTimeline.stop();
                    if (first && currentStreamingMessage == null) {
                        Message emptyMsg = new Message(MessageRole.AGENT,
                                "（API 未返回有效内容，请检查协议和模型配置是否正确）", respTime);
                        currentSession.addMessage(emptyMsg);
                        refreshChat();
                    }
                    if (currentStreamingMessage != null) {
                        if (reasoningBuilder.length() > 0) {
                            currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        }
                        // 最后一次增量更新，然后移除 streaming 标记
                        // 避免 refreshChat 全量 loadContent 导致强制滚到底部
                        updateStreamingChat();
                        chatEngine.executeScript(
                            "var el=document.getElementById('streaming-msg');if(el)el.removeAttribute('id');");
                    }
                    currentStreamingMessage = null;
                    streamingContent.setLength(0);
                    reasoningBuilder.setLength(0);
                    reasoningAutoExpanded = false;
                    contentStarted = false;
                    SessionStorage.save(currentSession);
                    resetSendButton();
                    maybeGenerateSessionName();
                });
            }

            @Override
            public void onError(String error) {
                Platform.runLater(() -> {
                    refreshTimeline.stop();
                    Message errMsg = new Message(MessageRole.AGENT, error, respTime);
                    currentSession.addMessage(errMsg);
                    refreshChat();
                    currentStreamingMessage = null;
                    streamingContent.setLength(0);
                    reasoningBuilder.setLength(0);
                    reasoningAutoExpanded = false;
                    contentStarted = false;
                    SessionStorage.save(currentSession);
                    resetSendButton();
                });
            }
        });
    }

    /** 构建单条消息的 HTML 片段。 */
    private String buildMessageHtml(Message msg, String timeStr, int index) {
        return switch (msg.getRole()) {
            case USER -> buildUserMessageHtml(msg, timeStr);
            case AGENT -> buildAgentMessageHtml(msg, timeStr, index);
            case SYSTEM -> "<div style='margin-bottom:4px; text-align:center;'>"
                    + "<span style='color:gray;font-size:11px;background:#fafafa;padding:3px 10px;border-radius:12px;'>"
                    + replaceEmojiInText(escapeHtml(msg.getContent())) + "</span></div>";
        };
    }

    private String buildUserMessageHtml(Message msg, String timeStr) {
        StringBuilder html = new StringBuilder();
        html.append("<div style='margin-bottom:4px; background:#e8f4fd; padding:6px; border-radius:6px; border-left:4px solid #2196f3;'>");
        html.append("<div style='color:rgb(0,100,200);font-size:13px;font-weight:600;margin-bottom:2px;'>[")
                .append(timeStr).append("] User</div>");
        html.append("<div style='color:#333;font-size:15px;'>").append(replaceEmojiInText(escapeHtml(msg.getContent()))).append("</div>");
        if (msg.getImagePaths() != null && !msg.getImagePaths().isEmpty()) {
            html.append("<div style='margin-top:4px;'>");
            for (String imgPath : msg.getImagePaths()) {
                String url = pathToFileUrl(imgPath);
                html.append("<a href='#' onclick='bridge.onFileLink(\"").append(escapeAttr(url)).append("\")'>")
                        .append("<img src='").append(url)
                        .append("' width='80' height='80' style='object-fit:cover;border-radius:4px;margin-right:4px;'></a>");
            }
            html.append("</div>");
        }
        html.append("</div>");
        return html.toString();
    }

    private String buildAgentMessageHtml(Message msg, String timeStr, int index) {
        StringBuilder agentHtml = new StringBuilder();
        boolean isStreaming = msg == currentStreamingMessage;
        agentHtml.append("<div ").append(isStreaming ? "id=\"streaming-msg\" " : "")
                .append("style='margin-bottom:4px; background:#f5f5f5; padding:6px; border-radius:6px; border-left:4px solid #4caf50;'>");
        agentHtml.append("<div style='color:rgb(0,150,0);font-size:13px;font-weight:600;margin-bottom:2px;'>[")
                .append(timeStr).append("] Agent</div>");

        if (msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            boolean expanded = expandedReasoningIndices.contains(index);
            agentHtml.append("<div style='margin-top:2px; margin-bottom:6px;'>");
            String arrow = expanded ? "▼" : "▶";
            agentHtml.append("<span class='reasoning-link' onclick='bridge.onToggleReasoning(")
                    .append(index).append(")' style='font-size:12px; color:#b0a000;'>思考过程 ").append(arrow).append("</span>");
            if (expanded) {
                agentHtml.append("<div style='margin-top:2px; background:#fffef2; padding:4px 8px; border-left:3px solid #ffc107; font-size:12px; color:#888; border-radius:4px;'>");
                agentHtml.append(replaceEmojiInText(escapeHtml(msg.getReasoningContent())));
                agentHtml.append("</div>");
            }
            agentHtml.append("</div>");
        }

        if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
            for (int ti = 0; ti < msg.getToolCalls().size(); ti++) {
                ToolCallInfo tc = msg.getToolCalls().get(ti);
                String key = index + "_" + ti;
                boolean expanded = expandedToolCallKeys.contains(key);
                String borderColor = tc.isError() ? "#e53935" : "#43a047";
                String bgColor = tc.isError() ? "#fff5f5" : "#f1f8e9";
                String arrow = expanded ? "▼" : "▶";
                agentHtml.append("<div style='margin-top:2px; margin-bottom:4px;'>");
                agentHtml.append("<span class='tool-link' onclick='bridge.onToggleTool(\"").append(key)
                        .append("\")' style='font-size:12px; color:").append(borderColor).append(";'>");
                agentHtml.append("🔧 ").append(escapeHtml(tc.getToolName())).append(" ").append(arrow).append("</span>");
                if (expanded) {
                    agentHtml.append("<div style='margin-top:2px; background:").append(bgColor)
                            .append("; padding:4px 8px; border-left:3px solid ").append(borderColor)
                            .append("; font-size:12px; color:#555; border-radius:4px;'>");
                    agentHtml.append("<div style='color:#888;'>参数: <code>")
                            .append(replaceEmojiInText(escapeHtml(tc.getArgs()))).append("</code></div>");
                    agentHtml.append("<div style='margin-top:2px; white-space:pre-wrap;'>")
                            .append(replaceEmojiInText(escapeHtml(tc.getResult()))).append("</div>");
                    agentHtml.append("</div>");
                }
                agentHtml.append("</div>");
            }
        }

        String rendered = replaceEmojiInText(markdownToHtml(msg.getContent()));
        agentHtml.append("<div style='color:#333;font-size:15px;'>").append(rendered).append("</div>");
        agentHtml.append("</div>");
        return agentHtml.toString();
    }

    /** 转义 HTML 属性值。 */
    private String escapeAttr(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 生成 file:// URL。 */
    private String pathToFileUrl(String path) {
        return Paths.get(path).toAbsolutePath().normalize().toUri().toString();
    }

    /** Markdown 转 HTML。 */
    private String markdownToHtml(String markdown) {
        if (markdown == null || markdown.isEmpty()) return "";
        return mdRenderer.render(mdParser.parse(markdown));
    }

    /** 转义 HTML 特殊字符。 */
    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /** 恢复发送按钮。 */
    private void resetSendButton() {
        isWaiting = false;
        sendButton.setText("发送");
        inputField.setDisable(false);
        inputField.requestFocus();
        sendButton.setDisable(inputField.getText().trim().isEmpty());
    }

    /** 追加系统消息。 */
    private Message appendSystemMessage(String msg) {
        String time = LocalDateTime.now().format(TIME_FORMATTER);
        Message message = new Message(MessageRole.SYSTEM, msg, time);
        currentSession.addMessage(message);
        refreshChat();
        return message;
    }

    /** 刷新模型菜单。 */
    private void refreshModelMenu() {
        modelMenu.getItems().clear();
        for (ModelConfig mc : config.getModels()) {
            CheckMenuItem item = new CheckMenuItem(mc.getName());
            item.setSelected(mc.getName().equals(config.getActiveModel()));
            item.setOnAction(e -> {
                config.setActiveModel(mc.getName());
                try { config.save(); } catch (Exception ex) { log.error("保存配置失败", ex); }
                refreshModelMenu();
                updateStatusLabel();
            });
            modelMenu.getItems().add(item);
        }
        if (config.getModels().isEmpty()) {
            MenuItem emptyItem = new MenuItem("(无模型配置)");
            emptyItem.setDisable(true);
            modelMenu.getItems().add(emptyItem);
        }
        updateStatusLabel();
    }

    /** 更新状态栏。 */
    private void updateStatusLabel() {
        if (statusLabel == null) return;
        ModelConfig active = config.getActiveModelConfig();
        StringBuilder text = new StringBuilder();
        if (active != null) {
            text.append("当前模型: ").append(active.getName()).append(" (").append(active.getProtocol()).append(")");
        } else {
            text.append("当前模型: (未设置)");
        }
        int enabledCount = (int) config.getMcpServers().stream().filter(s -> s.isEnabled()).count();
        if (enabledCount > 0) {
            int connectedCount = mcpClientManager != null ? mcpClientManager.getConnectedCount() : 0;
            text.append("  |  MCP: ").append(connectedCount).append("/").append(enabledCount);
        }
        statusLabel.setText(text.toString());
    }

    /** 显示模型配置对话框。 */
    private void showConfigDialog() {
        ConfigDialog dialog = new ConfigDialog(config);
        dialog.showAndWait().ifPresent(saved -> {
            if (saved) {
                config = Config.load();
                refreshModelMenu();
                updateStatusLabel();
            }
        });
    }

    /** 显示 MCP 配置对话框。 */
    private void showMcpConfigDialog() {
        McpConfigDialog dialog = new McpConfigDialog(config);
        dialog.showAndWait().ifPresent(saved -> {
            if (saved) {
                config = Config.load();
                refreshMcpConnection();
            }
        });
    }

    /** 刷新 MCP 连接。 */
    private void refreshMcpConnection() {
        if (mcpClientManager != null) {
            mcpClientManager.disconnectAll();
            mcpClientManager.connectAll(config.getMcpServers());
        }
        updateStatusLabel();
    }

    /** 删除会话。 */
    private void deleteSession(int index) {
        if (index < 0 || index >= sessions.size()) return;
        Session target = sessions.get(index);

        Alert confirm = new Alert(Alert.AlertType.WARNING,
                "确定删除会话 \"" + target.getName() + "\"?",
                ButtonType.YES, ButtonType.NO);
        confirm.setTitle("删除会话");
        confirm.setHeaderText(null);
        confirm.initOwner(sendButton.getScene().getWindow());
        if (confirm.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) return;

        boolean wasCurrent = (target == currentSession);
        if (target.getFileId() != null) {
            SessionStorage.delete(target.getFileId());
        }

        suppressSessionSelection = true;
        try {
            sessions.remove(index);
            sessionListView.getItems().remove(index);
        } finally {
            suppressSessionSelection = false;
        }

        if (wasCurrent) {
            currentSession = new Session("新会话");
            sessionListView.getSelectionModel().clearSelection();
            refreshChat();
            appendSystemMessage("欢迎使用 wxwagent!").setSendToLlm(false);
            appendSystemMessage("在底部输入框输入你的需求，点击发送开始会话。").setSendToLlm(false);
        } else {
            int curIdx = sessions.indexOf(currentSession);
            if (curIdx >= 0) {
                suppressSessionSelection = true;
                try {
                    sessionListView.getSelectionModel().select(curIdx);
                } finally {
                    suppressSessionSelection = false;
                }
            }
        }
    }

    /** 选择图片文件。 */
    private void chooseImages() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择图片");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("图片文件", "*.jpg", "*.jpeg", "*.png", "*.gif", "*.webp"));
        List<File> files = chooser.showOpenMultipleDialog(sendButton.getScene().getWindow());
        if (files != null) {
            for (File file : files) {
                if (!pendingImages.contains(file)) {
                    pendingImages.add(file);
                }
            }
            refreshImagePreview();
            sendButton.setDisable(inputField.getText().trim().isEmpty() && pendingImages.isEmpty());
        }
    }

    /** 刷新图片预览面板。 */
    private void refreshImagePreview() {
        imagePreviewPanel.getChildren().clear();
        if (pendingImages.isEmpty()) {
            imagePreviewPanel.setVisible(false);
            imagePreviewPanel.setManaged(false);
        } else {
            imagePreviewPanel.setVisible(true);
            imagePreviewPanel.setManaged(true);
            for (File file : pendingImages) {
                imagePreviewPanel.getChildren().add(createThumbnailNode(file));
            }
        }
    }

    /** 创建图片缩略图节点。 */
    private HBox createThumbnailNode(File file) {
        HBox box = new HBox(2);
        box.setPadding(new Insets(2));

        ImageView imgView = new ImageView();
        imgView.setFitWidth(48);
        imgView.setFitHeight(48);
        imgView.setPreserveRatio(true);
        try {
            imgView.setImage(new Image(file.toURI().toString(), 48, 48, true, true));
        } catch (Exception e) {
            log.warn("生成缩略图失败: {}", file, e);
        }

        Button removeBtn = new Button("×");
        removeBtn.setStyle("-fx-font-weight: bold; -fx-font-size: 10px;");
        removeBtn.setFocusTraversable(false);
        removeBtn.setOnAction(e -> {
            pendingImages.remove(file);
            refreshImagePreview();
            sendButton.setDisable(inputField.getText().trim().isEmpty() && pendingImages.isEmpty());
        });

        box.getChildren().addAll(imgView, removeBtn);
        return box;
    }

    /** 复制图片到 .wxwagent/images/ 目录。 */
    private String copyImageToStorage(File source) {
        try {
            Path dir = Paths.get(System.getProperty("user.dir"), ".wxwagent", "images");
            Files.createDirectories(dir);
            String name = source.getName().toLowerCase();
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            String targetName = "img_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 10000) + ext;
            Path target = dir.resolve(targetName);
            Files.copy(source.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
            return target.toString();
        } catch (IOException e) {
            log.error("复制图片到存储目录失败: {}", source, e);
            return null;
        }
    }

    /** 从剪贴板粘贴图片。AWT 剪贴板优先（Windows 原生格式支持最好），JavaFX 剪贴板兜底。 */
    private boolean pasteImageFromClipboard() {
        // 优先 AWT：Windows 上原生支持 DIB/DIBV5/PNG 等所有剪贴板格式
        try {
            java.awt.datatransfer.Clipboard awtClipboard = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
            if (awtClipboard.isDataFlavorAvailable(java.awt.datatransfer.DataFlavor.imageFlavor)) {
                java.awt.Image awtImage = (java.awt.Image) awtClipboard.getData(java.awt.datatransfer.DataFlavor.imageFlavor);
                BufferedImage bi = awtImageToBufferedImage(awtImage);
                if (bi != null) {
                    File file = saveBufferedImage(bi);
                    if (file != null) {
                        addPendingImage(file);
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("AWT 剪贴板读取失败，尝试 JavaFX 剪贴板", e);
        }

        // 回退 JavaFX 剪贴板
        javafx.scene.input.Clipboard clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        if (clipboard.hasImage()) {
            Image image = clipboard.getImage();
            if (image != null) {
                BufferedImage bi = fxImageToBufferedImage(image);
                if (bi != null) {
                    File file = saveBufferedImage(bi);
                    if (file != null) {
                        addPendingImage(file);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void addPendingImage(File file) {
        pendingImages.add(file);
        refreshImagePreview();
        sendButton.setDisable(inputField.getText().trim().isEmpty() && pendingImages.isEmpty());
    }

    /** AWT Image → BufferedImage。 */
    private BufferedImage awtImageToBufferedImage(java.awt.Image awtImage) {
        int w = awtImage.getWidth(null);
        int h = awtImage.getHeight(null);
        if (w <= 0 || h <= 0) return null;
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g2d = bi.createGraphics();
        g2d.drawImage(awtImage, 0, 0, null);
        g2d.dispose();
        return bi;
    }

    /** JavaFX Image → BufferedImage。使用 getArgb 单像素读取，强设不透明。 */
    private BufferedImage fxImageToBufferedImage(Image image) {
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        if (w <= 0 || h <= 0) return null;
        javafx.scene.image.PixelReader reader = image.getPixelReader();
        if (reader == null) return null;
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                bi.setRGB(x, y, reader.getArgb(x, y) | 0xFF000000);
            }
        }
        return bi;
    }

    /** 保存 BufferedImage 为 PNG。 */
    private File saveBufferedImage(BufferedImage bi) {
        try {
            Path dir = Paths.get(System.getProperty("user.dir"), ".wxwagent", "images");
            Files.createDirectories(dir);
            String name = "img_clip_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 10000) + ".png";
            Path target = dir.resolve(name);
            ImageIO.write(bi, "png", target.toFile());
            return target.toFile();
        } catch (IOException e) {
            log.error("保存剪贴板图片失败", e);
            return null;
        }
    }

    /** 显示图片预览对话框。 */
    private void showImagePreviewDialog(File file) {
        Stage dialog = new Stage();
        dialog.setTitle("图片预览");
        dialog.initModality(Modality.APPLICATION_MODAL);
        dialog.initOwner(sendButton.getScene().getWindow());

        ImageView imageView = new ImageView();
        imageView.setImage(new Image(file.toURI().toString()));
        imageView.setPreserveRatio(true);

        ScrollPane scroll = new ScrollPane(imageView);
        scroll.setStyle("-fx-background-color: black;");

        Scene scene = new Scene(scroll, 800, 600);
        dialog.setScene(scene);
        imageView.fitWidthProperty().bind(scene.widthProperty().subtract(40));
        imageView.fitHeightProperty().bind(scene.heightProperty().subtract(60));
        dialog.show();
    }

    /** 判断文件是否为图片。 */
    private boolean isImageFile(Path path) {
        String name = path.getFileName().toString().toLowerCase();
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                || name.endsWith(".gif") || name.endsWith(".webp") || name.endsWith(".bmp");
    }

    /** 显示 Alert 对话框。 */
    private void showAlert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type, message);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.initOwner(sendButton.getScene().getWindow());
        alert.showAndWait();
    }

    private static String toApiRole(MessageRole role) {
        return switch (role) {
            case USER -> "user";
            case AGENT -> "assistant";
            case SYSTEM -> "system";
        };
    }

    // ---- JavaScript 桥接 ----

    /** JS 桥接类，处理 WebView 中的交互点击。 */
    public class JSBridge {
        public void onToggleReasoning(int index) {
            Platform.runLater(() -> {
                if (expandedReasoningIndices.contains(index)) {
                    expandedReasoningIndices.remove(index);
                } else {
                    expandedReasoningIndices.add(index);
                }
                refreshChat();
            });
        }

        public void onToggleTool(String key) {
            Platform.runLater(() -> {
                if (expandedToolCallKeys.contains(key)) {
                    expandedToolCallKeys.remove(key);
                } else {
                    expandedToolCallKeys.add(key);
                }
                refreshChat();
            });
        }

        public void onFileLink(String url) {
            Platform.runLater(() -> {
                try {
                    Path path = Paths.get(new java.net.URI(url));
                    if (Files.exists(path) && isImageFile(path)) {
                        showImagePreviewDialog(path.toFile());
                    }
                } catch (Exception ex) {
                    log.warn("打开图片预览失败", ex);
                }
            });
        }
    }

    // ---- 会话列表单元格 ----

    private static final String MENU_LABEL_STYLE = "-fx-font-weight: bold; -fx-font-size: 16px; -fx-text-fill: #787878;";
    private static final String MENU_LABEL_HOVER_STYLE = "-fx-font-weight: bold; -fx-font-size: 16px; -fx-text-fill: #333333;";
    private static final String CELL_STYLE = "-fx-background-color: transparent;";
    private static final String CELL_HOVER_STYLE = "-fx-background-color: #e8e8e8;";
    private static final String CELL_SELECTED_STYLE = "-fx-background-color: #d0d0d0;";

    private class SessionListCell extends ListCell<String> {
        private final BorderPane content = new BorderPane();
        private final Label nameLabel = new Label();
        private final Label menuLabel = new Label("⋯");

        SessionListCell() {
            menuLabel.setMinWidth(28);
            menuLabel.setAlignment(Pos.CENTER_RIGHT);
            content.setLeft(nameLabel);
            content.setRight(menuLabel);
            content.setPadding(new Insets(4, 8, 4, 4));

            menuLabel.addEventFilter(MouseEvent.MOUSE_PRESSED, Event::consume);
            menuLabel.addEventFilter(MouseEvent.MOUSE_CLICKED, e -> {
                int idx = getIndex();
                if (idx >= 0 && idx < sessions.size()) {
                    ContextMenu ctxMenu = new ContextMenu();
                    MenuItem deleteItem = new MenuItem("删除");
                    deleteItem.setOnAction(ev -> deleteSession(idx));
                    ctxMenu.getItems().add(deleteItem);
                    ctxMenu.show(menuLabel, javafx.geometry.Side.BOTTOM, 0, 0);
                }
                e.consume();
            });

            setOnMouseClicked(e -> {
                int idx = getIndex();
                if (idx >= 0 && idx < sessions.size()) {
                    switchSession(idx);
                }
            });
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setStyle(null);
                menuLabel.setStyle(null);
            } else {
                nameLabel.setText(item);
                setGraphic(content);
                updateCellStyle();
                menuLabel.setStyle(MENU_LABEL_STYLE);

                menuLabel.setOnMouseEntered(e -> menuLabel.setStyle(MENU_LABEL_HOVER_STYLE));
                menuLabel.setOnMouseExited(e -> menuLabel.setStyle(MENU_LABEL_STYLE));

                setOnMouseEntered(e -> { if (!isSelected()) setStyle(CELL_HOVER_STYLE); });
                setOnMouseExited(e -> updateCellStyle());
            }
        }

        private void updateCellStyle() {
            setStyle(isSelected() ? CELL_SELECTED_STYLE : CELL_STYLE);
        }
    }
}
