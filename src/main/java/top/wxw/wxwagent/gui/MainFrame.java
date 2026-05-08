package top.wxw.wxwagent.gui;

import top.wxw.wxwagent.agent.Agent;
import top.wxw.wxwagent.agent.StreamingCallback;
import top.wxw.wxwagent.chat.ChatMessage;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.config.ModelConfig;
import top.wxw.wxwagent.mcp.McpClientManager;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

/**
 * 主窗口界面，提供类似 ChatGPT 的会话交互体验。
 * 左侧为会话列表，右侧为聊天记录和输入框。
 */
@Slf4j
public class MainFrame extends JFrame {
    private final Agent agent;
    private Config config;
    private final List<Session> sessions;
    private Session currentSession;

    private JList<String> sessionList;
    private DefaultListModel<String> sessionListModel;
    private JTextPane chatPane;
    private JTextField inputField;
    private JButton sendButton;
    private JMenu modelMenu;
    private JLabel statusLabel;
    private McpClientManager mcpClientManager;
    private JSplitPane splitPane;
    private JPanel leftRoot;
    private CardLayout leftLayout;
    private boolean leftCollapsed = false;
    private static final int LEFT_EXPANDED_WIDTH = 200;
    private static final int LEFT_COLLAPSED_WIDTH = 44;
    private static final String CARD_EXPANDED = "expanded";
    private static final String CARD_COLLAPSED = "collapsed";

    private volatile boolean isWaiting = false;
    private boolean suppressSessionSelection = false;
    private final StringBuilder streamingContent = new StringBuilder();
    private Message currentStreamingMessage = null;
    private final List<Extension> mdExtensions = List.of(TablesExtension.create());
    private final Parser mdParser = Parser.builder().extensions(mdExtensions).build();
    private final HtmlRenderer mdRenderer = HtmlRenderer.builder().extensions(mdExtensions).build();

    private final List<File> pendingImages = new ArrayList<>();
    private JPanel imagePreviewPanel;
    private final java.util.Set<Integer> expandedReasoningIndices = new java.util.HashSet<>();
    private final java.util.Set<String> expandedToolCallKeys = new java.util.HashSet<>();
    private final javax.swing.Timer refreshTimer = new javax.swing.Timer(30, e -> {
        if (currentStreamingMessage != null) {
            refreshChat();
        }
    });

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    public MainFrame() {
        Font globalFont = new Font("Dialog", Font.PLAIN, 14);
        UIManager.put("Label.font", globalFont);
        UIManager.put("Button.font", globalFont);
        UIManager.put("TextField.font", globalFont);
        UIManager.put("TextPane.font", globalFont);
        UIManager.put("List.font", globalFont);
        UIManager.put("Menu.font", globalFont);
        UIManager.put("MenuItem.font", globalFont);
        UIManager.put("CheckBoxMenuItem.font", globalFont);
        UIManager.put("TitledBorder.font", globalFont);

        agent = new Agent();
        config = Config.load();
        sessions = new ArrayList<>();

        mcpClientManager = new McpClientManager();
        agent.setMcpClientManager(mcpClientManager);

        setTitle("wxwagent - AI Agent");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (mcpClientManager != null) {
                    mcpClientManager.disconnectAll();
                }
            }
        });
        setSize(1000, 700);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        setJMenuBar(createMenuBar());
        add(createMainPanel(), BorderLayout.CENTER);
        updateStatusLabel();

        loadHistorySessions();
        createNewSession();
    }

    /** 初始化 MCP 连接（应在后台线程调用，避免阻塞 UI）。 */
    public void initializeMcp() {
        mcpClientManager.connectAll(config.getMcpServers());
        SwingUtilities.invokeLater(this::updateStatusLabel);
    }

    /** 创建顶部菜单栏。 */
    private JMenuBar createMenuBar() {
        JMenuBar menuBar = new JMenuBar();
        menuBar.setLayout(new FlowLayout(FlowLayout.LEFT, 0, 0));

        JMenu fileMenu = new JMenu("文件");
        JMenuItem newSessionItem = createMenuItem("新建会话", e -> createNewSession());
        JMenuItem exitItem = createMenuItem("退出", e -> System.exit(0));
        fileMenu.add(newSessionItem);
        fileMenu.addSeparator();
        fileMenu.add(exitItem);

        JMenu configMenu = new JMenu("配置");
        JMenuItem setItem = createMenuItem("模型配置", e -> showConfigDialog());
        JMenuItem mcpConfigItem = createMenuItem("MCP 配置", e -> showMcpConfigDialog());
        configMenu.add(setItem);
        configMenu.addSeparator();
        configMenu.add(mcpConfigItem);

        modelMenu = new JMenu("模型");
        refreshModelMenu();

        menuBar.add(fileMenu);
        menuBar.add(configMenu);
        menuBar.add(modelMenu);

        return menuBar;
    }

    private JMenuItem createMenuItem(String text, java.awt.event.ActionListener listener) {
        JMenuItem item = new JMenuItem(text);
        item.setHorizontalAlignment(SwingConstants.LEFT);
        item.setPreferredSize(new Dimension(160, item.getPreferredSize().height));
        item.addActionListener(listener);
        return item;
    }

    /** 创建主界面面板，包含左侧会话列表和右侧聊天区域。 */
    private JPanel createMainPanel() {
        sessionListModel = new DefaultListModel<>();
        sessionList = new JList<>(sessionListModel) {
            @Override
            protected void processMouseEvent(MouseEvent e) {
                if (e.getID() == MouseEvent.MOUSE_PRESSED) {
                    int idx = locationToIndex(e.getPoint());
                    if (idx >= 0 && idx < getModel().getSize()) {
                        Rectangle bounds = getCellBounds(idx, idx);
                        if (bounds != null && bounds.contains(e.getPoint())) {
                            if (e.getX() >= bounds.x + bounds.width - SessionCellRenderer.BUTTON_WIDTH) {
                                showSessionPopupMenu(idx, e.getX(), e.getY());
                                return;
                            }
                            super.processMouseEvent(e);
                            return;
                        }
                    }
                    // 点击在空白区域，不传递给父类以避免意外选中最后一条
                    return;
                }
                super.processMouseEvent(e);
            }
        };
        sessionList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sessionList.setCellRenderer(new SessionCellRenderer());
        sessionList.addListSelectionListener(e -> {
            if (suppressSessionSelection) return;
            if (!e.getValueIsAdjusting()) {
                int idx = sessionList.getSelectedIndex();
                if (idx >= 0 && idx < sessions.size()) {
                    switchSession(idx);
                }
            }
        });

        JScrollPane sessionScroll = new JScrollPane(sessionList);
        sessionScroll.setBorder(BorderFactory.createEmptyBorder());

        leftRoot = buildLeftPanel(sessionScroll);

        chatPane = new JTextPane();
        chatPane.setEditable(false);
        chatPane.setCaret(new javax.swing.text.DefaultCaret() {
            @Override
            public void paint(Graphics g) {}
        });
        HTMLEditorKit kit = new HTMLEditorKit();
        StyleSheet css = kit.getStyleSheet();
        css.addRule("body { font-family: 'Segoe UI', 'Segoe UI Emoji', 'Microsoft YaHei', sans-serif; font-size: 14pt; margin: 4px; line-height: 1.4; }");
        css.addRule("pre { font-family: Monospaced; background: #f5f5f5; padding: 6px; border-radius: 4px; margin: 2px 0; }");
        css.addRule("code { font-family: Monospaced; background: #f5f5f5; padding: 2px 4px; border-radius: 3px; }");
        css.addRule("p { margin: 2px 0; }");
        css.addRule("ul, ol { margin: 2px 0; padding-left: 20px; }");
        css.addRule("li { margin: 2px 0; }");
        css.addRule("blockquote { border-left: 3px solid #ccc; margin: 2px 0; padding-left: 8px; color: #666; }");
        css.addRule("h1, h2, h3, h4 { margin: 4px 0 2px; }");
        css.addRule("table { border-collapse: collapse; margin: 2px 0; }");
        css.addRule("th, td { border: 1px solid #ddd; padding: 4px 8px; }");
        css.addRule("th { background: #f5f5f5; }");
        chatPane.setEditorKit(kit);
        chatPane.setDocument(kit.createDefaultDocument());
        chatPane.addHyperlinkListener(e -> {
            if (e.getEventType() == javax.swing.event.HyperlinkEvent.EventType.ACTIVATED) {
                String desc = e.getDescription();
                if (desc == null) return;
                if (desc.startsWith("toggle_reasoning:")) {
                    try {
                        int idx = Integer.parseInt(desc.substring("toggle_reasoning:".length()));
                        if (expandedReasoningIndices.contains(idx)) {
                            expandedReasoningIndices.remove(idx);
                        } else {
                            expandedReasoningIndices.add(idx);
                        }
                        int savedPos = chatPane.getCaretPosition();
                        refreshChat();
                        chatPane.setCaretPosition(Math.min(savedPos, chatPane.getDocument().getLength()));
                    } catch (NumberFormatException ignored) {}
                    return;
                }
                if (desc.startsWith("toggle_tool:")) {
                    String key = desc.substring("toggle_tool:".length());
                    if (expandedToolCallKeys.contains(key)) {
                        expandedToolCallKeys.remove(key);
                    } else {
                        expandedToolCallKeys.add(key);
                    }
                    int savedPos = chatPane.getCaretPosition();
                    refreshChat();
                    chatPane.setCaretPosition(Math.min(savedPos, chatPane.getDocument().getLength()));
                    return;
                }
                if (desc.startsWith("file:")) {
                    try {
                        Path path = Paths.get(new java.net.URI(desc));
                        if (Files.exists(path) && isImageFile(path)) {
                            showImagePreviewDialog(path.toFile());
                        }
                    } catch (Exception ex) {
                        log.warn( "打开图片预览失败", ex);
                    }
                }
            }
        });

        JScrollPane chatScroll = new JScrollPane(chatPane);
        chatScroll.setBorder(BorderFactory.createEmptyBorder());

        inputField = new JTextField();
        inputField.setFont(new Font("Monospaced", Font.PLAIN, 14));
        inputField.addActionListener(e -> {
            if (!isWaiting && (!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty())) {
                sendMessage();
            }
        });
        inputField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if ((e.isControlDown() || e.isMetaDown()) && e.getKeyCode() == KeyEvent.VK_V) {
                    if (pasteImageFromClipboard()) {
                        e.consume();
                    }
                }
            }
        });

        sendButton = new JButton("发送");
        sendButton.setEnabled(false);
        sendButton.addActionListener(e -> {
            if (isWaiting) {
                agent.cancel();
                currentStreamingMessage = null;
                streamingContent.setLength(0);
                refreshTimer.stop();
                resetSendButton();
            } else if (!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty()) {
                sendMessage();
            }
        });

        inputField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updateSendButton();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updateSendButton();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updateSendButton();
            }

            private void updateSendButton() {
                if (!isWaiting) {
                    sendButton.setEnabled(!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty());
                }
            }
        });

        JButton imageButton = new JButton("📎");
        imageButton.setToolTipText("选择图片");
        imageButton.setFocusPainted(false);
        imageButton.addActionListener(e -> chooseImages());

        statusLabel = new JLabel("当前模型: (未设置)");
        statusLabel.setFont(new Font("Monospaced", Font.PLAIN, 14));
        statusLabel.setBorder(new EmptyBorder(5, 10, 0, 10));
        statusLabel.setForeground(Color.DARK_GRAY);

        imagePreviewPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        imagePreviewPanel.setVisible(false);

        JPanel inputPanel = new JPanel(new BorderLayout(5, 0));
        inputPanel.setBorder(new EmptyBorder(10, 10, 10, 10));
        inputPanel.add(imageButton, BorderLayout.WEST);
        inputPanel.add(inputField, BorderLayout.CENTER);
        inputPanel.add(sendButton, BorderLayout.EAST);

        JPanel inputWrapper = new JPanel(new BorderLayout());
        inputWrapper.add(imagePreviewPanel, BorderLayout.NORTH);
        inputWrapper.add(inputPanel, BorderLayout.CENTER);

        JPanel bottomPanel = new JPanel(new BorderLayout());
        bottomPanel.add(statusLabel, BorderLayout.NORTH);
        bottomPanel.add(inputWrapper, BorderLayout.SOUTH);

        JPanel rightPanel = new JPanel(new BorderLayout());
        rightPanel.add(chatScroll, BorderLayout.CENTER);
        rightPanel.add(bottomPanel, BorderLayout.SOUTH);

        splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftRoot, rightPanel);
        splitPane.setDividerLocation(LEFT_EXPANDED_WIDTH);
        splitPane.setDividerSize(6);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(splitPane, BorderLayout.CENTER);
        return panel;
    }
    /** 构建左侧会话栏：CardLayout 包裹展开/收起两个视图。 */
    private JPanel buildLeftPanel(JScrollPane sessionScroll) {
        // ---- 展开视图 ----
        JButton collapseBtn = new JButton("«"); // «
        collapseBtn.setToolTipText("收起");
        collapseBtn.setFocusPainted(false);
        collapseBtn.setMargin(new Insets(2, 8, 2, 8));
        collapseBtn.addActionListener(e -> toggleLeftPanel());

        JButton newSessionBtn = new JButton("+ 新建会话");
        newSessionBtn.addActionListener(e -> createNewSession());
        newSessionBtn.setFocusPainted(false);
        newSessionBtn.setMargin(new Insets(6, 8, 6, 8));

        JPanel topRow = new JPanel(new BorderLayout(4, 0));
        topRow.add(newSessionBtn, BorderLayout.CENTER);
        topRow.add(collapseBtn, BorderLayout.EAST);

        JLabel title = new JLabel("会话记录");
        title.setBorder(new EmptyBorder(12, 6, 4, 0));

        JPanel topBar = new JPanel(new BorderLayout());
        topBar.setBorder(new EmptyBorder(4, 4, 0, 4));
        topBar.add(topRow, BorderLayout.NORTH);
        topBar.add(title, BorderLayout.SOUTH);

        JPanel expanded = new JPanel(new BorderLayout());
        expanded.add(topBar, BorderLayout.NORTH);
        expanded.add(sessionScroll, BorderLayout.CENTER);

        // ---- 收起视图 ----
        JButton expandBtn = new JButton("»"); // »
        expandBtn.setToolTipText("展开会话栏");
        expandBtn.setFocusPainted(false);
        expandBtn.addActionListener(e -> toggleLeftPanel());

        JButton newSessionIcon = new JButton("+");
        newSessionIcon.setToolTipText("新建会话");
        newSessionIcon.setFocusPainted(false);
        newSessionIcon.addActionListener(e -> createNewSession());

        Dimension iconSize = new Dimension(32, 30);
        for (JButton b : new JButton[]{expandBtn, newSessionIcon}) {
            b.setMaximumSize(iconSize);
            b.setPreferredSize(iconSize);
            b.setMinimumSize(iconSize);
            b.setMargin(new Insets(0, 0, 0, 0));
            b.setAlignmentX(Component.CENTER_ALIGNMENT);
        }

        JPanel collapsed = new JPanel();
        collapsed.setLayout(new BoxLayout(collapsed, BoxLayout.Y_AXIS));
        collapsed.setBorder(new EmptyBorder(8, 4, 8, 4));
        collapsed.add(expandBtn);
        collapsed.add(Box.createVerticalStrut(8));
        collapsed.add(newSessionIcon);
        collapsed.add(Box.createVerticalGlue());

        // ---- CardLayout 容器 ----
        leftLayout = new CardLayout();
        JPanel root = new JPanel(leftLayout);
        root.add(expanded, CARD_EXPANDED);
        root.add(collapsed, CARD_COLLAPSED);
        return root;
    }

    /** 在展开/收起两种状态间切换左侧会话栏。 */
    private void toggleLeftPanel() {
        leftCollapsed = !leftCollapsed;
        leftLayout.show(leftRoot, leftCollapsed ? CARD_COLLAPSED : CARD_EXPANDED);
        int width = leftCollapsed ? LEFT_COLLAPSED_WIDTH : LEFT_EXPANDED_WIDTH;
        splitPane.setDividerLocation(width);
        splitPane.setLastDividerLocation(width);
        splitPane.setEnabled(!leftCollapsed);
        leftRoot.revalidate();
    }

    /** 从磁盘加载所有历史会话到左侧列表。 */
    private void loadHistorySessions() {
        List<Session> history = SessionStorage.loadAll();
        // loadAll 返回的列表已按时间倒序排列（最新的在前）
        for (Session s : history) {
            sessions.add(s);
            sessionListModel.addElement(s.getName());
        }
    }

    /** 创建一个新会话并切换到它。如果当前会话已为空，则提示用户。 */
    private void createNewSession() {
        if (currentSession != null && !hasUserOrAgentMessage(currentSession)) {
            JOptionPane.showMessageDialog(this, "已经是新会话", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        currentSession = new Session("新会话");
        if (sessionList != null) {
            sessionList.clearSelection();
        }
        refreshChat();

        appendSystemMessage("欢迎使用 wxwagent!");
        appendSystemMessage("在底部输入框输入你的需求，点击发送开始会话。");
    }

    /** 判断会话中是否已存在用户或 Agent 的消息。 */
    private boolean hasUserOrAgentMessage(Session session) {
        for (Message msg : session.getMessages()) {
            if (msg.getRole() == MessageRole.USER || msg.getRole() == MessageRole.AGENT) {
                return true;
            }
        }
        return false;
    }

    /** 检查会话名称是否已存在。 */
    private boolean nameExists(String name) {
        for (Session s : sessions) {
            if (s.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 如果当前会话仍是默认名称，根据对话内容让大模型生成标题。 */
    private void maybeGenerateSessionName() {
        if (currentSession == null) {
            return;
        }
        String currentName = currentSession.getName();
        if (!currentName.startsWith("新会话")) {
            return;
        }
        String userInput = null;
        String agentReply = null;
        for (Message msg : currentSession.getMessages()) {
            if (msg.getRole() == MessageRole.USER && userInput == null) {
                userInput = msg.getContent();
            }
            if (msg.getRole() == MessageRole.AGENT && agentReply == null) {
                agentReply = msg.getContent();
            }
        }
        if (userInput == null || agentReply == null) {
            return;
        }
        ModelConfig modelConfig = config.getActiveModelConfig();
        if (modelConfig == null) {
            return;
        }
        String truncatedUser = userInput.length() > 200 ? userInput.substring(0, 200) : userInput;
        String truncatedAgent = agentReply.length() > 200 ? agentReply.substring(0, 200) : agentReply;

        agent.generateTitle(truncatedUser, truncatedAgent, modelConfig, title -> {
            if (title == null || title.isEmpty()) {
                return;
            }
            String newName = title.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (newName.isEmpty()) {
                return;
            }
            if (nameExists(newName)) {
                newName = newName + " " + (System.currentTimeMillis() % 10000);
            }
            int idx = sessions.indexOf(currentSession);
            if (idx >= 0) {
                currentSession.setName(newName);
                sessionListModel.set(idx, newName);
                SessionStorage.save(currentSession);
            }
        });
    }

    /** 切换到指定索引的会话并刷新聊天区域。 */
    private void switchSession(int index) {
        currentSession = sessions.get(index);
        refreshChat();
    }

    /** 根据当前会话的消息列表刷新聊天显示。 */
    private void refreshChat() {
        StringBuilder html = new StringBuilder("<html><body>");
        List<Message> msgs = currentSession.getMessages();
        for (int i = 0; i < msgs.size(); i++) {
            Message msg = msgs.get(i);
            String time = msg.getTime() != null ? msg.getTime() : LocalDateTime.now().format(TIME_FORMATTER);
            html.append(buildMessageHtml(msg, time, i));
        }
        html.append("</body></html>");
        chatPane.setText(html.toString());
        chatPane.setCaretPosition(chatPane.getDocument().getLength());
        chatPane.paintImmediately(chatPane.getVisibleRect());
    }

    /** 发送用户输入的消息，并调用 Agent 处理。 */
    private void sendMessage() {
        String input = inputField.getText().trim();
        if (input.isEmpty() && pendingImages.isEmpty()) {
            return;
        }
        inputField.setText("");
        inputField.setEnabled(false);
        sendButton.setText("中止");
        sendButton.setEnabled(true);
        isWaiting = true;
        String time = LocalDateTime.now().format(TIME_FORMATTER);

        List<String> imagePaths = new ArrayList<>();
        for (File img : pendingImages) {
            String stored = copyImageToStorage(img);
            if (stored != null) {
                imagePaths.add(stored);
            }
        }
        pendingImages.clear();
        refreshImagePreview();

        // 首次发送时，将未存盘的临时会话加入列表
        if (currentSession.getFileId() == null) {
            sessions.add(0, currentSession);
            sessionListModel.insertElementAt(currentSession.getName(), 0);
            sessionList.setSelectedIndex(0);
        }

        Message userMsg = new Message(MessageRole.USER, input, time, imagePaths);
        currentSession.addMessage(userMsg);
        appendMessage();

        SessionStorage.save(currentSession);

        ModelConfig modelConfig = config.getActiveModelConfig();
        List<ChatMessage> chatHistory = currentSession.getMessages().stream()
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
                SwingUtilities.invokeLater(() -> {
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
                        refreshTimer.start();
                    } else {
                        if (reasoningAutoExpanded) {
                            int idx = currentSession.getMessages().indexOf(currentStreamingMessage);
                            if (idx >= 0) {
                                expandedReasoningIndices.remove(idx);
                            }
                            reasoningAutoExpanded = false;
                        }
                        currentStreamingMessage.setContent(streamingContent.toString());
                        // 定时器负责限流刷新，避免每个 token 都重建 HTML
                    }
                });
            }

            @Override
            public void onReasoningContent(String content) {
                SwingUtilities.invokeLater(() -> {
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
                        refreshTimer.start();
                    } else if (!contentStarted && !reasoningAutoExpanded && reasoningBuilder.length() > 0) {
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        int idx = currentSession.getMessages().indexOf(currentStreamingMessage);
                        if (idx >= 0) {
                            expandedReasoningIndices.add(idx);
                            reasoningAutoExpanded = true;
                        }
                        // 定时器负责限流刷新
                    } else {
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                        // 定时器负责限流刷新
                    }
                });
            }

            @Override
            public void onToolCall(String toolName, String args, String result, boolean isError) {
                SwingUtilities.invokeLater(() -> {
                    if (currentStreamingMessage == null) {
                        currentStreamingMessage = new Message(MessageRole.AGENT, "", respTime);
                        currentSession.addMessage(currentStreamingMessage);
                        refreshChat();
                    }
                    currentStreamingMessage.getToolCalls().add(
                            new ToolCallInfo(toolName, args, result, isError));
                    refreshChat();
                });
            }

            @Override
            public boolean onToolApprovalRequired(String toolName, Map<String, Object> args) {
                try {
                    java.util.concurrent.atomic.AtomicBoolean approved = new java.util.concurrent.atomic.AtomicBoolean(false);
                    SwingUtilities.invokeAndWait(() -> {
                        StringBuilder argsStr = new StringBuilder();
                        if (args != null) {
                            for (Map.Entry<String, Object> e : args.entrySet()) {
                                String val = String.valueOf(e.getValue());
                                if (val.length() > 200) val = val.substring(0, 200) + "...";
                                argsStr.append("  ").append(e.getKey()).append(": ").append(val).append("\n");
                            }
                        }
                        String message = "工具 \"" + toolName + "\" 请求执行，是否允许？\n\n参数:\n" + argsStr;
                        int choice = JOptionPane.showConfirmDialog(
                                MainFrame.this,
                                message,
                                "工具执行审批 - " + toolName,
                                JOptionPane.YES_NO_OPTION,
                                JOptionPane.WARNING_MESSAGE
                        );
                        approved.set(choice == JOptionPane.YES_OPTION);
                    });
                    return approved.get();
                } catch (Exception e) {
                    log.warn("审批弹窗失败，默认拒绝: {}", e.getMessage());
                    return false;
                }
            }

            @Override
            public void onComplete() {
                SwingUtilities.invokeLater(() -> {
                    refreshTimer.stop();
                    if (first && currentStreamingMessage == null) {
        Message emptyMsg = new Message(MessageRole.AGENT, "（API 未返回有效内容，请检查协议和模型配置是否正确）", respTime);
                        currentSession.addMessage(emptyMsg);
                        appendMessage();
                    }
                    if (currentStreamingMessage != null && reasoningBuilder.length() > 0) {
                        currentStreamingMessage.setReasoningContent(reasoningBuilder.toString());
                    }
                    currentStreamingMessage = null;
                    refreshChat();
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
                SwingUtilities.invokeLater(() -> {
                    refreshTimer.stop();
Message errMsg = new Message(MessageRole.AGENT, error, respTime);
                    currentSession.addMessage(errMsg);
                    appendMessage();
                    currentStreamingMessage = null;
                    streamingContent.setLength(0);
                    reasoningAutoExpanded = false;
                    contentStarted = false;
                    SessionStorage.save(currentSession);
                    resetSendButton();
                });
            }
        });
    }

    /** 在聊天区域追加一条消息（HTML 渲染）。 */
    private void appendMessage() {
        refreshChat();
    }

    /** 构建单条消息的 HTML 片段。 */
    private String buildMessageHtml(Message msg, String time, int index) {
        switch (msg.getRole()) {
            case USER -> {
                StringBuilder html = new StringBuilder();
                html.append("<div style='margin-bottom:4px; background:#e8f4fd; padding:6px; border-radius:6px; border-left:4px solid #2196f3;'>");
                html.append("<div style='color:rgb(0,100,200);font-size:13pt;font-weight:bold;margin-bottom:2px;'>[").append(time).append("] User</div>");
                html.append("<div style='color:#333;font-size:15pt;'>").append(escapeHtml(msg.getContent())).append("</div>");
                if (msg.getImagePaths() != null && !msg.getImagePaths().isEmpty()) {
                    html.append("<div style='margin-top:4px;'>");
                    for (String imgPath : msg.getImagePaths()) {
                        String url = pathToFileUrl(imgPath);
                        Dimension size = computeThumbnailSize(imgPath, 80, 80);
                        html.append("<a href='").append(url).append("'>")
                            .append("<img src='").append(url)
                            .append("' width='").append(size.width)
                            .append("' height='").append(size.height)
                            .append("' style='border-radius:4px;margin-right:4px;cursor:pointer;'></a>");
                    }
                    html.append("</div>");
                }
                html.append("</div>");
                return html.toString();
            }
            case AGENT -> {
                StringBuilder agentHtml = new StringBuilder();
                agentHtml.append("<div style='margin-bottom:4px; background:#f5f5f5; padding:6px; border-radius:6px; border-left:4px solid #4caf50;'>");
                agentHtml.append("<div style='color:rgb(0,150,0);font-size:13pt;font-weight:bold;margin-bottom:2px;'>[").append(time).append("] Agent</div>");
                if (msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
                    boolean expanded = expandedReasoningIndices.contains(index);
                    agentHtml.append("<div style='margin-top:2px; margin-bottom:6px;'>");
                    String arrow = expanded ? "▼" : "▶";
                    agentHtml.append("<a href='toggle_reasoning:").append(index).append("' style='font-size:12pt; color:#b0a000; text-decoration:none;'>思考过程 ").append(arrow).append("</a>");
                    if (expanded) {
                        agentHtml.append("<div style='margin-top:2px; background:#fffef2; padding:4px 8px; border-left:3px solid #ffc107; font-size:12pt; color:#888; border-radius:4px;'>");
                        agentHtml.append(escapeHtml(msg.getReasoningContent()));
                        agentHtml.append("</div>");
                    }
                    agentHtml.append("</div>");
                }
                // 工具调用列表
                if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                    for (int ti = 0; ti < msg.getToolCalls().size(); ti++) {
                        ToolCallInfo tc = msg.getToolCalls().get(ti);
                        String key = index + "_" + ti;
                        boolean expanded = expandedToolCallKeys.contains(key);
                        String borderColor = tc.isError() ? "#e53935" : "#43a047";
                        String bgColor = tc.isError() ? "#fff5f5" : "#f1f8e9";
                        String arrow = expanded ? "▼" : "▶";
                        agentHtml.append("<div style='margin-top:2px; margin-bottom:4px;'>");
                        agentHtml.append("<a href='toggle_tool:").append(key)
                                .append("' style='font-size:11pt; color:").append(borderColor)
                                .append("; text-decoration:none;'>");
                        agentHtml.append("🔧 ").append(escapeHtml(tc.getToolName())).append(" ").append(arrow);
                        agentHtml.append("</a>");
                        if (expanded) {
                            agentHtml.append("<div style='margin-top:2px; background:").append(bgColor)
                                    .append("; padding:4px 8px; border-left:3px solid ").append(borderColor)
                                    .append("; font-size:11pt; color:#555; border-radius:4px;'>");
                            agentHtml.append("<div style='color:#888;'>参数: <code>")
                                    .append(escapeHtml(tc.getArgs())).append("</code></div>");
                            agentHtml.append("<div style='margin-top:2px; white-space:pre-wrap;'>")
                                    .append(escapeHtml(tc.getResult())).append("</div>");
                            agentHtml.append("</div>");
                        }
                        agentHtml.append("</div>");
                    }
                }
                String rendered = markdownToHtml(msg.getContent());
                agentHtml.append("<div style='color:#333;font-size:15pt;'>").append(rendered).append("</div>");
                agentHtml.append("</div>");
                return agentHtml.toString();
            }
            case SYSTEM -> {
                return "<div style='margin-bottom:4px; text-align:center;'>"
                        + "<span style='color:gray;font-size:12pt;background:#fafafa;padding:3px 10px;border-radius:12px;'>" + escapeHtml(msg.getContent()) + "</span>"
                        + "</div>";
            }
            default -> {
                return "";
            }
        }
    }

    /** 将本地文件路径转换为 file:// URL（兼容 Windows）。 */
    private String pathToFileUrl(String path) {
        Path p = Paths.get(path).toAbsolutePath().normalize();
        return p.toUri().toString();
    }

    /** 读取图片并按比例缩放到不超过 maxW x maxH，返回缩放后的尺寸。 */
    private Dimension computeThumbnailSize(String path, int maxW, int maxH) {
        try {
            Image img = ImageIO.read(new File(path));
            if (img != null) {
                int w = img.getWidth(null);
                int h = img.getHeight(null);
                if (w > 0 && h > 0 && (w > maxW || h > maxH)) {
                    double scale = Math.min((double) maxW / w, (double) maxH / h);
                    w = (int) (w * scale);
                    h = (int) (h * scale);
                }
                return new Dimension(Math.max(1, w), Math.max(1, h));
            }
        } catch (IOException e) {
            log.warn( "读取图片尺寸失败: " + path, e);
        }
        return new Dimension(maxW, maxH);
    }

    /** 判断文件是否为常见图片格式。 */
    private boolean isImageFile(Path path) {
        String name = path.getFileName().toString().toLowerCase();
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                || name.endsWith(".gif") || name.endsWith(".webp") || name.endsWith(".bmp");
    }

    /** 弹出对话框放大预览单张图片。 */
    private void showImagePreviewDialog(File file) {
        JDialog dialog = new JDialog(this, "图片预览", true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(this);

        ImageIcon original = new ImageIcon(file.getAbsolutePath());
        JLabel label = new JLabel(original, SwingConstants.CENTER);
        label.setOpaque(true);
        label.setBackground(Color.BLACK);

        JScrollPane scroll = new JScrollPane(label);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        dialog.add(scroll);

        // 等布局完成后按窗口大小自适应缩放，保持不超过窗口
        SwingUtilities.invokeLater(() -> {
            int maxW = dialog.getWidth() - 40;
            int maxH = dialog.getHeight() - 60;
            Image img = original.getImage();
            int w = img.getWidth(null);
            int h = img.getHeight(null);
            if (w <= 0 || h <= 0) return;
            if (w > maxW || h > maxH) {
                double scale = Math.min((double) maxW / w, (double) maxH / h);
                w = (int) (w * scale);
                h = (int) (h * scale);
                Image scaled = img.getScaledInstance(w, h, Image.SCALE_SMOOTH);
                label.setIcon(new ImageIcon(scaled));
            }
        });

        dialog.setVisible(true);
    }

    /** 将 Markdown 文本转换为 HTML。 */
    private String markdownToHtml(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        return mdRenderer.render(mdParser.parse(markdown));
    }

    /** 转义 HTML 特殊字符。 */
    private String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /** 恢复发送按钮为可用状态。 */
    private void resetSendButton() {
        isWaiting = false;
        sendButton.setText("发送");
        inputField.setEnabled(true);
        inputField.requestFocusInWindow();
        sendButton.setEnabled(!inputField.getText().trim().isEmpty());
    }

    /** 追加一条系统消息到当前会话并显示。 */
    private void appendSystemMessage(String msg) {
        String time = LocalDateTime.now().format(TIME_FORMATTER);
        Message systemMsg = new Message(MessageRole.SYSTEM, msg, time);
        currentSession.addMessage(systemMsg);
        appendMessage();
    }

    /** 刷新模型菜单，列出所有可切换的模型配置，并更新状态栏。 */
    private void refreshModelMenu() {
        modelMenu.removeAll();
        for (ModelConfig mc : config.getModels()) {
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(mc.getName());
            item.setSelected(mc.getName().equals(config.getActiveModel()));
            item.addActionListener(e -> {
                config.setActiveModel(mc.getName());
                try {
                    config.save();
                } catch (Exception ex) {
                    log.error( "保存配置失败", ex);
                }
                refreshModelMenu();
                updateStatusLabel();
            });
            modelMenu.add(item);
        }
        if (config.getModels().isEmpty()) {
            JMenuItem emptyItem = new JMenuItem("(无模型配置)");
            emptyItem.setEnabled(false);
            modelMenu.add(emptyItem);
        }
        updateStatusLabel();
    }

    /** 更新底部状态栏显示当前激活的模型配置。 */
    private void updateStatusLabel() {
        if (statusLabel == null) {
            return;
        }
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

    /** 打开配置对话框，保存成功后重新加载配置并刷新模型菜单和状态栏。 */
    private void showConfigDialog() {
        ConfigDialog dialog = new ConfigDialog(this, config);
        dialog.setVisible(true);
        if (dialog.isSaved()) {
            config = Config.load();
            refreshModelMenu();
            updateStatusLabel();
        }
    }

    /** 打开 MCP 配置对话框，保存成功后重新加载配置并刷新连接。 */
    private void showMcpConfigDialog() {
        McpConfigDialog dialog = new McpConfigDialog(this, config);
        dialog.setVisible(true);
        if (dialog.isSaved()) {
            config = Config.load();
            refreshMcpConnection();
        }
    }

    /** 断开并重新连接所有配置的 MCP Server。 */
    private void refreshMcpConnection() {
        if (mcpClientManager != null) {
            mcpClientManager.disconnectAll();
            mcpClientManager.connectAll(config.getMcpServers());
        }
        updateStatusLabel();
    }

    /** 弹出会话操作菜单。 */
    private void showSessionPopupMenu(int index, int x, int y) {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem deleteItem = new JMenuItem("删除");
        deleteItem.addActionListener(e -> deleteSession(index));
        menu.add(deleteItem);
        menu.show(sessionList, x, y);
    }

    /** 删除指定索引的会话。 */
    private void deleteSession(int index) {
        if (index < 0 || index >= sessions.size()) return;
        Session target = sessions.get(index);
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "确定删除会话 \"" + target.getName() + "\"?",
                "删除会话",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.YES_OPTION) return;

        boolean wasCurrent = (target == currentSession);
        if (target.getFileId() != null) {
            SessionStorage.delete(target.getFileId());
        }

        suppressSessionSelection = true;
        try {
            sessions.remove(index);
            sessionListModel.remove(index);
        } finally {
            suppressSessionSelection = false;
        }

        if (wasCurrent) {
            currentSession = new Session("新会话");
            sessionList.clearSelection();
            refreshChat();
            appendSystemMessage("欢迎使用 wxwagent!");
            appendSystemMessage("在底部输入框输入你的需求，点击发送开始会话。");
        } else {
            int curIdx = sessions.indexOf(currentSession);
            if (curIdx >= 0) {
                suppressSessionSelection = true;
                try {
                    sessionList.setSelectedIndex(curIdx);
                } finally {
                    suppressSessionSelection = false;
                }
            }
        }
    }

    /** 打开文件选择器，选择本地图片添加到待发送列表。 */
    private void chooseImages() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter("图片文件 (*.jpg, *.jpeg, *.png, *.gif, *.webp)", "jpg", "jpeg", "png", "gif", "webp"));
        int result = chooser.showOpenDialog(this);
        if (result == JFileChooser.APPROVE_OPTION) {
            for (File file : chooser.getSelectedFiles()) {
                if (!pendingImages.contains(file)) {
                    pendingImages.add(file);
                }
            }
            refreshImagePreview();
            sendButton.setEnabled(!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty());
        }
    }

    /** 刷新输入框上方的图片缩略图预览面板。 */
    private void refreshImagePreview() {
        imagePreviewPanel.removeAll();
        if (pendingImages.isEmpty()) {
            imagePreviewPanel.setVisible(false);
        } else {
            imagePreviewPanel.setVisible(true);
            for (File file : pendingImages) {
                JPanel thumb = createThumbnailPanel(file);
                imagePreviewPanel.add(thumb);
            }
        }
        imagePreviewPanel.revalidate();
        imagePreviewPanel.repaint();
    }

    /** 为单个待发送图片创建带删除按钮的缩略图面板。 */
    private JPanel createThumbnailPanel(File file) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));

        ImageIcon icon = createThumbnailIcon(file, 48, 48);
        JLabel imgLabel = new JLabel(icon);
        imgLabel.setToolTipText(file.getName());
        panel.add(imgLabel, BorderLayout.CENTER);

        JButton removeBtn = new JButton("×");
        removeBtn.setFont(removeBtn.getFont().deriveFont(Font.BOLD, 10f));
        removeBtn.setMargin(new Insets(0, 2, 0, 2));
        removeBtn.setFocusPainted(false);
        removeBtn.addActionListener(e -> {
            pendingImages.remove(file);
            refreshImagePreview();
            sendButton.setEnabled(!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty());
        });
        panel.add(removeBtn, BorderLayout.EAST);

        return panel;
    }

    /** 读取图片文件并缩放为指定尺寸的缩略图。 */
    private ImageIcon createThumbnailIcon(File file, int width, int height) {
        try {
            Image img = javax.imageio.ImageIO.read(file);
            if (img != null) {
                Image scaled = img.getScaledInstance(width, height, Image.SCALE_SMOOTH);
                return new ImageIcon(scaled);
            }
        } catch (IOException e) {
            log.warn( "生成缩略图失败: " + file, e);
        }
        return new ImageIcon(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB));
    }

    /** 将用户选择的图片复制到 .wxwagent/images/ 目录，返回目标路径。 */
    private String copyImageToStorage(File source) {
        try {
            Path dir = Paths.get(System.getProperty("user.dir"), ".wxwagent", "images");
            Files.createDirectories(dir);
            String ext = "";
            String name = source.getName().toLowerCase();
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                ext = name.substring(dot);
            }
            String targetName = "img_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 10000) + ext;
            Path target = dir.resolve(targetName);
            Files.copy(source.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
            return target.toString();
        } catch (IOException e) {
            log.error( "复制图片到存储目录失败: " + source, e);
            return null;
        }
    }

    /** 尝试从系统剪贴板粘贴图片到待发送列表。返回 true 表示成功拦截粘贴事件。 */
    private boolean pasteImageFromClipboard() {
        Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        Transferable contents = clipboard.getContents(null);
        if (contents == null || !contents.isDataFlavorSupported(DataFlavor.imageFlavor)) {
            return false;
        }
        try {
            Image image = (Image) contents.getTransferData(DataFlavor.imageFlavor);
            File file = saveClipboardImage(image);
            if (file != null) {
                pendingImages.add(file);
                refreshImagePreview();
                sendButton.setEnabled(!inputField.getText().trim().isEmpty() || !pendingImages.isEmpty());
                return true;
            }
        } catch (Exception e) {
            log.warn( "从剪贴板读取图片失败", e);
        }
        return false;
    }

    /** 将剪贴板中的 Image 保存为 PNG 文件到 .wxwagent/images/ 目录。 */
    private File saveClipboardImage(Image image) {
        try {
            Path dir = Paths.get(System.getProperty("user.dir"), ".wxwagent", "images");
            Files.createDirectories(dir);
            String name = "img_clip_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 10000) + ".png";
            Path target = dir.resolve(name);
            BufferedImage buffered = toBufferedImage(image);
            ImageIO.write(buffered, "png", target.toFile());
            return target.toFile();
        } catch (IOException e) {
            log.error( "保存剪贴板图片失败", e);
            return null;
        }
    }

    /** 将任意 Image 转换为 BufferedImage。 */
    private BufferedImage toBufferedImage(Image image) {
        if (image instanceof BufferedImage) {
            return (BufferedImage) image;
        }
        BufferedImage buffered = new BufferedImage(
                image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = buffered.createGraphics();
        g2d.drawImage(image, 0, 0, null);
        g2d.dispose();
        return buffered;
    }

    /** 会话列表单元格渲染器，在右侧绘制 "⋯" 操作按钮。 */
    private static class SessionCellRenderer extends JPanel implements ListCellRenderer<String> {
        static final int BUTTON_WIDTH = 28;
        private final JLabel nameLabel = new JLabel();
        private final JLabel menuLabel = new JLabel("⋯", SwingConstants.CENTER);

        SessionCellRenderer() {
            super(new BorderLayout());
            setBorder(new EmptyBorder(4, 8, 4, 0));
            nameLabel.setBorder(new EmptyBorder(0, 0, 0, 4));
            menuLabel.setPreferredSize(new Dimension(BUTTON_WIDTH, 0));
            menuLabel.setForeground(new Color(120, 120, 120));
            menuLabel.setFont(menuLabel.getFont().deriveFont(Font.BOLD, 16f));
            add(nameLabel, BorderLayout.CENTER);
            add(menuLabel, BorderLayout.EAST);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends String> list, String value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            nameLabel.setText(value);
            if (isSelected) {
                setBackground(list.getSelectionBackground());
                nameLabel.setForeground(list.getSelectionForeground());
                menuLabel.setForeground(list.getSelectionForeground());
            } else {
                setBackground(list.getBackground());
                nameLabel.setForeground(list.getForeground());
                menuLabel.setForeground(new Color(120, 120, 120));
            }
            setOpaque(true);
            return this;
        }
    }

    /** 将内部 MessageRole 映射为 API 要求的角色字符串。 */
    private static String toApiRole(MessageRole role) {
        return switch (role) {
            case USER -> "user";
            case AGENT -> "assistant";
            case SYSTEM -> "system";
        };
    }

    /** 消息角色枚举。 */
    enum MessageRole { USER, AGENT, SYSTEM }

    /** 一次工具调用的记录。 */
    @Getter
    @AllArgsConstructor
    static class ToolCallInfo {
        private final String toolName;
        private final String args;
        private final String result;
        private final boolean isError;
    }

    /** 单条聊天消息。 */
    @Getter
    @Setter
    static class Message {
        private final MessageRole role;
        private String content;
        private String reasoningContent;
        private final String time;
        private List<String> imagePaths;
        private List<ToolCallInfo> toolCalls;

        Message(MessageRole role, String content, String time) {
            this.role = role;
            this.content = content;
            this.time = time;
            this.imagePaths = new ArrayList<>();
            this.toolCalls = new ArrayList<>();
        }

        Message(MessageRole role, String content, String time, List<String> imagePaths) {
            this.role = role;
            this.content = content;
            this.time = time;
            this.imagePaths = imagePaths != null ? imagePaths : new ArrayList<>();
            this.toolCalls = new ArrayList<>();
        }
    }

    /** 会话实体，包含名称、消息列表和持久化信息。 */
    @Getter
    static class Session {
        private String name;
        private final List<Message> messages;
        private String fileId;
        private String createdAt;

        public Session(String name) {
            this.name = name;
            this.messages = new ArrayList<>();
            this.fileId = null;
            this.createdAt = java.time.LocalDateTime.now().toString();
        }

        public Session(String name, String fileId, String createdAt) {
            this.name = name;
            this.messages = new ArrayList<>();
            this.fileId = fileId;
            this.createdAt = createdAt;
        }

        public void setName(String name) {
            this.name = name;
        }

        public void addMessage(Message msg) {
            messages.add(msg);
        }

        public void setFileId(String fileId) {
            this.fileId = fileId;
        }

        public void setCreatedAt(String createdAt) {
            this.createdAt = createdAt;
        }
    }
}
