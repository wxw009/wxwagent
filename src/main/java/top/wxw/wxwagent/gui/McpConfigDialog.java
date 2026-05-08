package top.wxw.wxwagent.gui;

import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.mcp.McpClientManager;
import top.wxw.wxwagent.mcp.McpServerConfig;
import top.wxw.wxwagent.mcp.McpTool;
import lombok.extern.slf4j.Slf4j;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


/**
 * MCP Server 配置管理对话框，支持添加、删除、编辑多个 MCP Server。
 */
@Slf4j
public class McpConfigDialog extends JDialog {

    private final Config config;
    private final List<McpServerConfig> serverList;
    private McpServerConfig selectedServer;

    private JList<String> nameList;
    private DefaultListModel<String> nameListModel;
    private JTextField nameField;
    private JComboBox<McpServerConfig.TransportType> transportBox;
    private JTextField commandField;
    private JTextField urlField;
    private JTextArea envArea;
    private JCheckBox enabledCheck;
    private JButton testButton;
    private JButton viewToolsBtn;

    private boolean saved = false;

    public McpConfigDialog(JFrame parent, Config config) {
        super(parent, "MCP Server 配置管理", true);
        this.config = config;
        this.serverList = new ArrayList<>();
        for (McpServerConfig sc : config.getMcpServers()) {
            serverList.add(copy(sc));
        }

        setSize(600, 450);
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout(10, 10));
        ((JPanel) getContentPane()).setBorder(new EmptyBorder(10, 10, 10, 10));

        add(createLeftPanel(), BorderLayout.WEST);
        add(createRightPanel(), BorderLayout.CENTER);
        add(createButtonPanel(), BorderLayout.SOUTH);

        if (!serverList.isEmpty()) {
            nameList.setSelectedIndex(0);
            loadServerIntoForm(serverList.get(0));
        } else {
            updateFormState();
        }
    }

    private JPanel createLeftPanel() {
        nameListModel = new DefaultListModel<>();
        for (McpServerConfig sc : serverList) {
            nameListModel.addElement((sc.isBuiltin() ? "[内置] " : "") + sc.getName());
        }
        nameList = new JList<>(nameListModel);
        nameList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        nameList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = nameList.getSelectedIndex();
                if (idx >= 0 && idx < serverList.size()) {
                    saveFormToCurrentServer();
                    selectedServer = serverList.get(idx);
                    loadServerIntoForm(selectedServer);
                }
            }
        });

        JScrollPane scroll = new JScrollPane(nameList);
        scroll.setPreferredSize(new Dimension(140, 0));

        JButton addBtn = new JButton("添加");
        addBtn.addActionListener(e -> addServer());
        JButton delBtn = new JButton("删除");
        delBtn.addActionListener(e -> deleteServer());

        JPanel btnPanel = new JPanel(new GridLayout(1, 2, 5, 0));
        btnPanel.add(addBtn);
        btnPanel.add(delBtn);

        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createTitledBorder("Server 列表"));
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(btnPanel, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel createRightPanel() {
        nameField = new JTextField(20);
        transportBox = new JComboBox<>(McpServerConfig.TransportType.values());
        transportBox.addActionListener(e -> updateTransportFields());
        commandField = new JTextField(20);
        urlField = new JTextField(20);
        envArea = new JTextArea(4, 20);
        envArea.setLineWrap(true);
        envArea.setWrapStyleWord(true);
        envArea.setToolTipText("每行一个环境变量，格式: KEY=VALUE");
        enabledCheck = new JCheckBox("启用");
        enabledCheck.setSelected(true);

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder("配置详情"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(5, 5, 5, 5);
        gbc.fill = GridBagConstraints.HORIZONTAL;

        addRow(panel, gbc, 0, "名称:", nameField);
        addRow(panel, gbc, 1, "传输方式:", transportBox);
        addRow(panel, gbc, 2, "命令:", commandField);
        addRow(panel, gbc, 3, "URL:", urlField);

        gbc.gridx = 0;
        gbc.gridy = 4;
        gbc.weightx = 0;
        gbc.gridwidth = 1;
        panel.add(new JLabel("环境变量:"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1;
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weighty = 1;
        panel.add(new JScrollPane(envArea), gbc);

        gbc.gridx = 0;
        gbc.gridy = 5;
        gbc.gridwidth = 2;
        gbc.weighty = 0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.anchor = GridBagConstraints.WEST;
        panel.add(enabledCheck, gbc);

        testButton = new JButton("检测连通");
        testButton.addActionListener(e -> testConnection());
        viewToolsBtn = new JButton("查看工具");
        viewToolsBtn.addActionListener(e -> viewTools());

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        btnRow.add(testButton);
        btnRow.add(viewToolsBtn);

        gbc.gridx = 0;
        gbc.gridy = 6;
        gbc.gridwidth = 2;
        gbc.weighty = 0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.anchor = GridBagConstraints.WEST;
        panel.add(btnRow, gbc);

        gbc.gridy = 7;
        gbc.weighty = 1;
        gbc.fill = GridBagConstraints.BOTH;
        panel.add(new JLabel(), gbc);

        return panel;
    }

    private void addRow(JPanel panel, GridBagConstraints gbc, int row, String label, JComponent field) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0;
        gbc.gridwidth = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weighty = 0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1;
        panel.add(field, gbc);
    }

    private void updateTransportFields() {
        boolean editable = selectedServer != null && !selectedServer.isBuiltin();
        McpServerConfig.TransportType type = (McpServerConfig.TransportType) transportBox.getSelectedItem();
        boolean isStdio = type == McpServerConfig.TransportType.STDIO;
        commandField.setEnabled(editable && isStdio);
        urlField.setEnabled(editable && !isStdio);
    }

    private JPanel createButtonPanel() {
        JButton saveBtn = new JButton("保存");
        saveBtn.addActionListener(e -> saveConfig());
        JButton cancelBtn = new JButton("取消");
        cancelBtn.addActionListener(e -> dispose());

        JPanel panel = new JPanel();
        panel.add(saveBtn);
        panel.add(cancelBtn);
        return panel;
    }

    private void loadServerIntoForm(McpServerConfig sc) {
        selectedServer = sc;
        if (sc != null) {
            nameField.setText(sc.getName());
            transportBox.setSelectedItem(sc.getTransport());
            commandField.setText(sc.getCommand() != null ? sc.getCommand() : "");
            urlField.setText(sc.getUrl() != null ? sc.getUrl() : "");
            envArea.setText(formatEnv(sc.getEnv()));
            enabledCheck.setSelected(sc.isEnabled());
        }
        updateFormState();
        updateTransportFields();
    }

    private void saveFormToCurrentServer() {
        if (selectedServer != null) {
            if (!selectedServer.isBuiltin()) {
                selectedServer.setName(nameField.getText().trim());
                selectedServer.setTransport((McpServerConfig.TransportType) transportBox.getSelectedItem());
                selectedServer.setCommand(commandField.getText().trim());
                selectedServer.setUrl(urlField.getText().trim());
                selectedServer.setEnv(parseEnv(envArea.getText()));
            }
            selectedServer.setEnabled(enabledCheck.isSelected());
            int idx = serverList.indexOf(selectedServer);
            if (idx >= 0) {
                nameListModel.set(idx, (selectedServer.isBuiltin() ? "[内置] " : "") + selectedServer.getName());
            }
        }
    }

    private void addServer() {
        saveFormToCurrentServer();
        int num = serverList.size() + 1;
        String name = "MCP Server " + num;
        while (nameExists(name)) {
            num++;
            name = "MCP Server " + num;
        }
        McpServerConfig sc = new McpServerConfig();
        sc.setName(name);
        sc.setTransport(McpServerConfig.TransportType.STDIO);
        sc.setCommand("");
        sc.setUrl("");
        sc.setEnv(new HashMap<>());
        sc.setEnabled(true);
        serverList.add(sc);
        nameListModel.addElement(name);
        nameList.setSelectedIndex(serverList.size() - 1);
        loadServerIntoForm(sc);
    }

    private void deleteServer() {
        int idx = nameList.getSelectedIndex();
        if (idx < 0) {
            return;
        }
        McpServerConfig sc = serverList.get(idx);
        if (sc.isBuiltin()) {
            JOptionPane.showMessageDialog(this, "内置 MCP Server 无法删除", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        serverList.remove(idx);
        nameListModel.remove(idx);
        int newIdx = Math.min(idx, serverList.size() - 1);
        nameList.setSelectedIndex(newIdx);
        if (newIdx >= 0) {
            loadServerIntoForm(serverList.get(newIdx));
        } else {
            selectedServer = null;
            nameField.setText("");
            transportBox.setSelectedIndex(0);
            commandField.setText("");
            urlField.setText("");
            envArea.setText("");
            enabledCheck.setSelected(true);
            updateFormState();
        }
    }

    private void updateFormState() {
        boolean enabled = selectedServer != null;
        boolean isBuiltin = enabled && selectedServer.isBuiltin();
        nameField.setEnabled(enabled && !isBuiltin);
        transportBox.setEnabled(enabled && !isBuiltin);
        commandField.setEnabled(enabled && !isBuiltin);
        urlField.setEnabled(enabled && !isBuiltin);
        envArea.setEnabled(enabled && !isBuiltin);
        enabledCheck.setEnabled(enabled);
        testButton.setEnabled(enabled && !isBuiltin);
        viewToolsBtn.setEnabled(enabled);
    }

    private boolean nameExists(String name) {
        for (McpServerConfig sc : serverList) {
            if (sc.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private void saveConfig() {
        saveFormToCurrentServer();
        for (int i = 0; i < serverList.size(); i++) {
            for (int j = i + 1; j < serverList.size(); j++) {
                if (serverList.get(i).getName().equals(serverList.get(j).getName())) {
                    JOptionPane.showMessageDialog(this,
                            "名称不能重复: " + serverList.get(i).getName(),
                            "错误", JOptionPane.ERROR_MESSAGE);
                    return;
                }
            }
        }
        for (McpServerConfig sc : serverList) {
            if (sc.getName().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Server 名称不能为空", "配置不完整", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (sc.isBuiltin()) {
                continue;
            }
            if (sc.getTransport() == McpServerConfig.TransportType.STDIO && sc.getCommand().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "[" + sc.getName() + "] STDIO 模式下命令不能为空",
                        "配置不完整", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (sc.getTransport() != McpServerConfig.TransportType.STDIO && sc.getUrl().isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "[" + sc.getName() + "] SSE/Streamable 模式下 URL 不能为空",
                        "配置不完整", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        config.getMcpServers().clear();
        config.getMcpServers().addAll(serverList);
        try {
            config.save();
            saved = true;
            dispose();
        } catch (Exception ex) {
            log.error( "保存 MCP 配置失败", ex);
            JOptionPane.showMessageDialog(this, "保存失败: " + ex.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    public boolean isSaved() {
        return saved;
    }

    private void viewTools() {
        saveFormToCurrentServer();
        if (selectedServer == null) {
            JOptionPane.showMessageDialog(this, "请先选择一个 MCP Server", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        viewToolsBtn.setEnabled(false);
        viewToolsBtn.setText("查询中...");
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() {
                McpClientManager tempManager = new McpClientManager();
                try {
                    tempManager.connectAll(List.of(selectedServer));
                    List<McpTool> tools = tempManager.listAllTools();
                    if (tools.isEmpty()) {
                        return "未发现工具。请确认 MCP Server 已正确配置并运行。";
                    }
                    StringBuilder sb = new StringBuilder();
                    sb.append("共 ").append(tools.size()).append(" 个工具:\n\n");
                    for (int i = 0; i < tools.size(); i++) {
                        McpTool tool = tools.get(i);
                        sb.append("【").append(i + 1).append("】").append(tool.getOriginalName()).append("\n");
                        if (tool.getDescription() != null && !tool.getDescription().isEmpty()) {
                            sb.append("    描述: ").append(tool.getDescription()).append("\n");
                        }
                        if (tool.isRequiresApproval()) {
                            sb.append("    ⚠ 需要人工审批\n");
                        }
                        sb.append("\n");
                    }
                    return sb.toString();
                } catch (Exception e) {
                    log.warn("查看工具失败", e);
                    return "查询失败: " + e.getMessage();
                } finally {
                    try { tempManager.disconnectAll(); } catch (Exception ignored) {}
                }
            }

            @Override
            protected void done() {
                viewToolsBtn.setText("查看工具");
                viewToolsBtn.setEnabled(true);
                try {
                    showResultDialog(get(), JOptionPane.INFORMATION_MESSAGE);
                } catch (Exception e) {
                    showResultDialog("查询异常: " + e.getMessage(), JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        worker.execute();
    }

    private void testConnection() {
        saveFormToCurrentServer();
        if (selectedServer == null) {
            JOptionPane.showMessageDialog(this, "请先选择一个 MCP Server", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String validateMsg = validateServer(selectedServer);
        if (validateMsg != null) {
            JOptionPane.showMessageDialog(this, validateMsg, "配置不完整", JOptionPane.WARNING_MESSAGE);
            return;
        }
        testButton.setEnabled(false);
        testButton.setText("检测中...");
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() {
                return doTestConnection(selectedServer);
            }

            @Override
            protected void done() {
                testButton.setText("检测连通");
                testButton.setEnabled(true);
                try {
                    String result = get();
                    showResultDialog(result, result.startsWith("连接成功") ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
                } catch (Exception e) {
                    showResultDialog("检测异常: " + stackTraceToString(e), JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        worker.execute();
    }

    private String doTestConnection(McpServerConfig cfg) {
        McpClientManager tempManager = new McpClientManager();
        try {
            tempManager.connectAll(List.of(cfg));
            int connected = tempManager.getConnectedCount();
            if (connected > 0) {
                List<McpTool> tools = tempManager.listAllTools();
                return "连接成功！发现 " + tools.size() + " 个可用工具。";
            } else {
                String lastError = tempManager.getLastError();
                if (lastError != null) {
                    return lastError;
                }
                return "连接失败：无法连接到 MCP Server，请检查命令或 URL 是否正确。";
            }
        } catch (Throwable e) {
            log.warn( "MCP 检测连通失败", e);
            StringBuilder sb = new StringBuilder();
            sb.append("连接失败\n\n");
            sb.append("配置: ").append(cfg.getName()).append("\n");
            sb.append("传输: ").append(cfg.getTransport()).append("\n");
            if (cfg.getTransport() == McpServerConfig.TransportType.STDIO) {
                sb.append("命令: ").append(cfg.getCommand()).append("\n");
            } else {
                sb.append("URL: ").append(cfg.getUrl()).append("\n");
            }
            sb.append("\n异常: ").append(e.getClass().getName()).append("\n");
            sb.append("消息: ").append(e.getMessage()).append("\n\n");
            sb.append("完整堆栈:\n");
            sb.append(stackTraceToString(e));
            return sb.toString();
        } finally {
            try {
                tempManager.disconnectAll();
            } catch (Exception ignored) {
            }
        }
    }

    private String validateServer(McpServerConfig sc) {
        if (sc.getName().isEmpty()) return "Server 名称不能为空";
        if (sc.getTransport() == McpServerConfig.TransportType.STDIO && sc.getCommand().isEmpty()) {
            return "STDIO 模式下命令不能为空";
        }
        if (sc.getTransport() != McpServerConfig.TransportType.STDIO && sc.getUrl().isEmpty()) {
            return "SSE/Streamable 模式下 URL 不能为空";
        }
        return null;
    }

    private void showResultDialog(String text, int messageType) {
        JTextArea textArea = new JTextArea(text);
        textArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        textArea.setEditable(false);
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        textArea.setCaretPosition(0);
        JScrollPane scrollPane = new JScrollPane(textArea);
        scrollPane.setPreferredSize(new Dimension(500, 300));
        String title = messageType == JOptionPane.INFORMATION_MESSAGE ? "检测结果" : "检测失败";
        JOptionPane.showMessageDialog(this, scrollPane, title, messageType);
    }

    private static String stackTraceToString(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        java.io.PrintWriter pw = new java.io.PrintWriter(sw);
        t.printStackTrace(pw);
        return sw.toString();
    }

    private static String formatEnv(Map<String, String> env) {
        if (env == null || env.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            sb.append(entry.getKey()).append("=").append(entry.getValue()).append("\n");
        }
        return sb.toString().trim();
    }

    private static Map<String, String> parseEnv(String text) {
        Map<String, String> map = new HashMap<>();
        if (text == null || text.isBlank()) {
            return map;
        }
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (!key.isEmpty()) {
                    map.put(key, value);
                }
            }
        }
        return map;
    }

    private static McpServerConfig copy(McpServerConfig src) {
        McpServerConfig dst = new McpServerConfig();
        dst.setName(src.getName());
        dst.setTransport(src.getTransport());
        dst.setCommand(src.getCommand());
        dst.setUrl(src.getUrl());
        dst.setEnv(src.getEnv() != null ? new HashMap<>(src.getEnv()) : new HashMap<>());
        dst.setEnabled(src.isEnabled());
        dst.setBuiltin(src.isBuiltin());
        dst.setBuiltinType(src.getBuiltinType());
        return dst;
    }
}
