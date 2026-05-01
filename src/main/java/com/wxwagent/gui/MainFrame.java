package com.wxwagent.gui;

import com.wxwagent.agent.Agent;
import com.wxwagent.agent.StreamingCallback;
import com.wxwagent.chat.ChatMessage;
import com.wxwagent.config.Config;
import com.wxwagent.config.ModelConfig;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.java.Log;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * 主窗口界面，提供类似 ChatGPT 的会话交互体验。
 * 左侧为会话列表，右侧为聊天记录和输入框。
 */
@Log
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

    private volatile boolean isWaiting = false;
    private final StringBuilder streamingContent = new StringBuilder();
    private Message currentStreamingMessage = null;
    private final List<Extension> mdExtensions = List.of(TablesExtension.create());
    private final Parser mdParser = Parser.builder().extensions(mdExtensions).build();
    private final HtmlRenderer mdRenderer = HtmlRenderer.builder().extensions(mdExtensions).build();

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

        setTitle("wxwagent - AI Agent");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1000, 700);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        setJMenuBar(createMenuBar());
        add(createMainPanel(), BorderLayout.CENTER);
        updateStatusLabel();

        loadHistorySessions();
        createNewSession();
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
        configMenu.add(setItem);

        modelMenu = new JMenu("模型");
        refreshModelMenu();

        JMenu helpMenu = new JMenu("帮助");
        JMenuItem helpItem = createMenuItem("使用帮助", e -> showHelp());
        helpMenu.add(helpItem);

        menuBar.add(fileMenu);
        menuBar.add(configMenu);
        menuBar.add(modelMenu);
        menuBar.add(helpMenu);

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
        sessionList = new JList<>(sessionListModel);
        sessionList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sessionList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = sessionList.getSelectedIndex();
                if (idx >= 0 && idx < sessions.size()) {
                    switchSession(idx);
                }
            }
        });

        JScrollPane sessionScroll = new JScrollPane(sessionList);
        sessionScroll.setBorder(BorderFactory.createEmptyBorder());

        JButton newSessionButton = new JButton("+ 新建会话");
        newSessionButton.addActionListener(e -> createNewSession());
        newSessionButton.setFocusPainted(false);

        JPanel leftPanel = new JPanel(new BorderLayout());
        leftPanel.setPreferredSize(new Dimension(180, 0));
        leftPanel.setBorder(BorderFactory.createTitledBorder("会话记录"));
        leftPanel.add(sessionScroll, BorderLayout.CENTER);
        leftPanel.add(newSessionButton, BorderLayout.SOUTH);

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

        JScrollPane chatScroll = new JScrollPane(chatPane);
        chatScroll.setBorder(BorderFactory.createEmptyBorder());

        inputField = new JTextField();
        inputField.setFont(new Font("Monospaced", Font.PLAIN, 14));
        inputField.addActionListener(e -> {
            if (!isWaiting && !inputField.getText().trim().isEmpty()) {
                sendMessage();
            }
        });

        sendButton = new JButton("发送");
        sendButton.setEnabled(false);
        sendButton.addActionListener(e -> {
            if (isWaiting) {
                agent.cancel();
                removeLoadingMessage();
                currentStreamingMessage = null;
                streamingContent.setLength(0);
                resetSendButton();
            } else if (!inputField.getText().trim().isEmpty()) {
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
                    sendButton.setEnabled(!inputField.getText().trim().isEmpty());
                }
            }
        });

        statusLabel = new JLabel("当前模型: (未设置)");
        statusLabel.setFont(new Font("Monospaced", Font.PLAIN, 14));
        statusLabel.setBorder(new EmptyBorder(5, 10, 0, 10));
        statusLabel.setForeground(Color.DARK_GRAY);

        JPanel inputPanel = new JPanel(new BorderLayout(5, 0));
        inputPanel.setBorder(new EmptyBorder(10, 10, 10, 10));
        inputPanel.add(inputField, BorderLayout.CENTER);
        inputPanel.add(sendButton, BorderLayout.EAST);

        JPanel bottomPanel = new JPanel(new BorderLayout());
        bottomPanel.add(statusLabel, BorderLayout.NORTH);
        bottomPanel.add(inputPanel, BorderLayout.SOUTH);

        JPanel rightPanel = new JPanel(new BorderLayout());
        rightPanel.add(chatScroll, BorderLayout.CENTER);
        rightPanel.add(bottomPanel, BorderLayout.SOUTH);

        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel);
        splitPane.setDividerLocation(180);
        splitPane.setOneTouchExpandable(true);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(splitPane, BorderLayout.CENTER);
        return panel;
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
        String name = "新会话";
        Session session = new Session(name);
        currentSession = session;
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
        for (Message msg : currentSession.getMessages()) {
            String time = msg.getTime() != null ? msg.getTime() : LocalDateTime.now().format(TIME_FORMATTER);
            html.append(buildMessageHtml(msg, time));
        }
        html.append("</body></html>");
        chatPane.setText(html.toString());
        chatPane.setCaretPosition(chatPane.getDocument().getLength());
    }

    /** 发送用户输入的消息，并调用 Agent 处理。 */
    private void sendMessage() {
        String input = inputField.getText().trim();
        if (input.isEmpty()) {
            return;
        }
        inputField.setText("");
        inputField.setEnabled(false);
        sendButton.setText("中止");
        sendButton.setEnabled(true);
        isWaiting = true;
        String time = LocalDateTime.now().format(TIME_FORMATTER);

        // 首次发送时，将未存盘的临时会话加入列表
        if (currentSession.getFileId() == null) {
            sessions.add(0, currentSession);
            sessionListModel.insertElementAt(currentSession.getName(), 0);
            sessionList.setSelectedIndex(0);
        }

        Message userMsg = new Message(MessageRole.USER, input, time);
        currentSession.addMessage(userMsg);
        appendMessage(userMsg);

        SessionStorage.save(currentSession);

        appendLoadingMessage();

        ModelConfig modelConfig = config.getActiveModelConfig();
        List<ChatMessage> chatHistory = currentSession.getMessages().stream()
                .map(m -> new ChatMessage(toApiRole(m.getRole()), m.getContent()))
                .toList();
        agent.process(input, chatHistory, modelConfig, new StreamingCallback() {
            private final String respTime = LocalDateTime.now().format(TIME_FORMATTER);
            private boolean first = true;

            @Override
            public void onChunk(String chunk) {
                SwingUtilities.invokeLater(() -> {
                    first = false;
                    removeLoadingMessage();
                    streamingContent.append(chunk);
                    if (currentStreamingMessage == null) {
                        currentStreamingMessage = new Message(MessageRole.AGENT, streamingContent.toString(), respTime);
                        currentSession.addMessage(currentStreamingMessage);
                        appendMessage(currentStreamingMessage);
                    } else {
                        currentStreamingMessage.setContent(streamingContent.toString());
                        refreshChat();
                    }
                });
            }

            @Override
            public void onComplete() {
                SwingUtilities.invokeLater(() -> {
                    if (first) {
                        removeLoadingMessage();
                        Message emptyMsg = new Message(MessageRole.AGENT, "（API 未返回有效内容，请检查协议和模型配置是否正确）", respTime);
                        currentSession.addMessage(emptyMsg);
                        appendMessage(emptyMsg);
                    }
                    currentStreamingMessage = null;
                    streamingContent.setLength(0);
                    SessionStorage.save(currentSession);
                    resetSendButton();
                    maybeGenerateSessionName();
                });
            }

            @Override
            public void onError(String error) {
                SwingUtilities.invokeLater(() -> {
                    removeLoadingMessage();
                    Message errMsg = new Message(MessageRole.AGENT, error, respTime);
                    currentSession.addMessage(errMsg);
                    appendMessage(errMsg);
                    currentStreamingMessage = null;
                    streamingContent.setLength(0);
                    SessionStorage.save(currentSession);
                    resetSendButton();
                });
            }
        });
    }

    /** 在聊天区域追加一条消息（HTML 渲染）。 */
    private void appendMessage(Message msg) {
        refreshChat();
    }

    /** 构建单条消息的 HTML 片段。 */
    private String buildMessageHtml(Message msg, String time) {
        switch (msg.getRole()) {
            case USER -> {
                return "<div style='margin-bottom:4px; background:#e8f4fd; padding:6px; border-radius:6px; border-left:4px solid #2196f3;'>"
                        + "<div style='color:rgb(0,100,200);font-size:13pt;font-weight:bold;margin-bottom:2px;'>[" + time + "] User</div>"
                        + "<div style='color:#333;font-size:15pt;'>" + escapeHtml(msg.getContent()) + "</div>"
                        + "</div>";
            }
            case AGENT -> {
                return "<div style='margin-bottom:4px; background:#f5f5f5; padding:6px; border-radius:6px; border-left:4px solid #4caf50;'>"
                        + "<div style='color:rgb(0,150,0);font-size:13pt;font-weight:bold;margin-bottom:2px;'>[" + time + "] Agent</div>"
                        + "<div style='color:#333;font-size:15pt;'>" + markdownToHtml(msg.getContent()) + "</div>"
                        + "</div>";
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
        appendMessage(systemMsg);
    }

    /** 在聊天区域显示"正在思考..."的临时提示。 */
    private void appendLoadingMessage() {
        String time = LocalDateTime.now().format(TIME_FORMATTER);
        Message loadingMsg = new Message(MessageRole.SYSTEM, "正在思考...", time);
        currentSession.addMessage(loadingMsg);
        appendMessage(loadingMsg);
    }

    /** 移除聊天区域中的"正在思考..."临时提示。 */
    private void removeLoadingMessage() {
        List<Message> msgs = currentSession.getMessages();
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Message msg = msgs.get(i);
            if (msg.getRole() == MessageRole.SYSTEM && "正在思考...".equals(msg.getContent())) {
                msgs.remove(i);
                refreshChat();
                break;
            }
        }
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
                    log.log(Level.SEVERE, "保存配置失败", ex);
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
        if (active != null) {
            statusLabel.setText("当前模型: " + active.getName() + " (" + active.getProtocol() + ")");
        } else {
            statusLabel.setText("当前模型: (未设置)");
        }
    }

    /** 显示使用帮助。 */
    private void showHelp() {
        JTextArea textArea = new JTextArea(
                "使用帮助\n\n" +
                "在底部输入框输入需求，按回车或点击发送即可与 Agent 会话。\n\n" +
                "通过菜单栏可以进行配置管理和新建会话。"
        );
        textArea.setFont(new Font("Dialog", Font.PLAIN, 14));
        textArea.setEditable(false);
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        textArea.setBackground(UIManager.getColor("Panel.background"));
        textArea.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JScrollPane scrollPane = new JScrollPane(textArea);
        scrollPane.setBorder(null);
        JOptionPane.showMessageDialog(this, scrollPane, "使用帮助", JOptionPane.INFORMATION_MESSAGE);
    }

    /** 在聊天区域显示当前配置信息。 */
    private void viewConfig() {
        appendSystemMessage("当前配置:");
        appendSystemMessage("workspace = " + config.getWorkspace());
        ModelConfig active = config.getActiveModelConfig();
        if (active != null) {
            appendSystemMessage("当前模型: " + active.getName());
            appendSystemMessage("  protocol = " + active.getProtocol());
            appendSystemMessage("  model = " + active.getModel());
            appendSystemMessage("  api_key = " + mask(active.getApiKey()));
            appendSystemMessage("  base_url = " + active.getBaseUrl());
        } else {
            appendSystemMessage("当前模型: (未设置)");
        }
        appendSystemMessage("所有模型配置:");
        for (ModelConfig mc : config.getModels()) {
            String mark = mc.getName().equals(config.getActiveModel()) ? " [*]" : "";
            appendSystemMessage("  " + mc.getName() + " (" + mc.getProtocol() + ")" + mark);
        }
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

    /** 将内部 MessageRole 映射为 API 要求的角色字符串。 */
    private static String toApiRole(MessageRole role) {
        return switch (role) {
            case USER -> "user";
            case AGENT -> "assistant";
            case SYSTEM -> "system";
        };
    }

    /** 对敏感字符串进行脱敏显示。 */
    private static String mask(String s) {
        if (s == null || s.isEmpty()) {
            return "(empty)";
        }
        if (s.length() <= 4) {
            return "****";
        }
        return s.substring(0, 2) + "****" + s.substring(s.length() - 2);
    }

    /** 消息角色枚举。 */
    enum MessageRole { USER, AGENT, SYSTEM }

    /** 单条聊天消息。 */
    @Getter
    @Setter
    @AllArgsConstructor
    static class Message {
        private final MessageRole role;
        private String content;
        private final String time;

        public Message(MessageRole role, String content) {
            this(role, content, null);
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

        public Session(String name, String fileId) {
            this(name, fileId, null);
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
