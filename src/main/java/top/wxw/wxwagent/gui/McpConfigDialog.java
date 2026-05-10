package top.wxw.wxwagent.gui;

import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.mcp.McpClientManager;
import top.wxw.wxwagent.mcp.McpServerConfig;
import top.wxw.wxwagent.mcp.McpTool;

import java.util.*;

/**
 * MCP Server 配置管理对话框（JavaFX），支持添加、删除、编辑多个 MCP Server。
 */
@Slf4j
public class McpConfigDialog {

    private final Stage stage;
    private final Config config;
    private final List<McpServerConfig> serverList;
    private McpServerConfig selectedServer;

    private ListView<String> nameList;
    private TextField nameField;
    private ComboBox<McpServerConfig.TransportType> transportBox;
    private TextField commandField;
    private TextField urlField;
    private TextArea envArea;
    private CheckBox enabledCheck;
    private Button testButton;
    private Button viewToolsBtn;

    private boolean saved = false;

    public McpConfigDialog(Config config) {
        this.config = config;
        this.serverList = new ArrayList<>();
        for (McpServerConfig sc : config.getMcpServers()) {
            serverList.add(copy(sc));
        }

        stage = new Stage();
        stage.setTitle("MCP Server 配置管理");
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setResizable(false);

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));
        root.setLeft(buildLeftPanel());
        root.setCenter(buildRightPanel());
        root.setBottom(buildButtonPanel());

        stage.setScene(new Scene(root, 600, 450));

        if (!serverList.isEmpty()) {
            nameList.getSelectionModel().select(0);
            loadServerIntoForm(serverList.get(0));
        } else {
            updateFormState();
        }
    }

    /** 显示对话框并等待结果。 */
    public Optional<Boolean> showAndWait() {
        stage.showAndWait();
        return Optional.of(saved);
    }

    private VBox buildLeftPanel() {
        nameList = new ListView<>();
        for (McpServerConfig sc : serverList) {
            nameList.getItems().add((sc.isBuiltin() ? "[内置] " : "") + sc.getName());
        }
        nameList.setPrefWidth(140);
        nameList.getSelectionModel().selectedIndexProperty().addListener((obs, oldIdx, newIdx) -> {
            int idx = newIdx != null ? newIdx.intValue() : -1;
            if (idx >= 0 && idx < serverList.size()) {
                saveFormToCurrentServer();
                selectedServer = serverList.get(idx);
                loadServerIntoForm(selectedServer);
            }
        });

        Button addBtn = new Button("添加");
        addBtn.setMaxWidth(Double.MAX_VALUE);
        addBtn.setOnAction(e -> addServer());
        Button delBtn = new Button("删除");
        delBtn.setMaxWidth(Double.MAX_VALUE);
        delBtn.setOnAction(e -> deleteServer());

        GridPane btnRow = new GridPane();
        btnRow.setHgap(5);
        btnRow.add(addBtn, 0, 0);
        btnRow.add(delBtn, 1, 0);
        btnRow.getColumnConstraints().addAll(
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true),
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true)
        );

        VBox box = new VBox(5);
        TitledPane titled = new TitledPane("Server 列表", nameList);
        titled.setCollapsible(false);
        box.getChildren().addAll(titled, btnRow);
        VBox.setVgrow(titled, Priority.ALWAYS);
        return box;
    }

    private VBox buildRightPanel() {
        Label detailTitle = new Label("配置详情");
        detailTitle.setFont(javafx.scene.text.Font.font("Monospaced", 13));
        detailTitle.setPadding(new Insets(0, 0, 4, 0));

        nameField = new TextField();
        transportBox = new ComboBox<>();
        transportBox.getItems().addAll(McpServerConfig.TransportType.values());
        transportBox.valueProperty().addListener((obs, oldVal, newVal) -> updateTransportFields());
        commandField = new TextField();
        urlField = new TextField();
        envArea = new TextArea();
        envArea.setPromptText("每行一个环境变量，格式: KEY=VALUE");
        envArea.setPrefRowCount(4);
        envArea.setWrapText(true);
        enabledCheck = new CheckBox("启用");
        enabledCheck.setSelected(true);

        HBox nameRow = makeRow("名称:", nameField);
        HBox transportRow = makeRow("传输方式:", transportBox);
        HBox commandRow = makeRow("命令:", commandField);
        HBox urlRow = makeRow("URL:", urlField);
        HBox envRow = makeRow("环境变量:", envArea);
        VBox.setVgrow(envRow, Priority.ALWAYS);

        testButton = new Button("检测连通");
        testButton.setOnAction(e -> testConnection());
        viewToolsBtn = new Button("查看工具");
        viewToolsBtn.setOnAction(e -> viewTools());

        HBox btnRow = new HBox(5);
        btnRow.getChildren().addAll(testButton, viewToolsBtn);

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        VBox box = new VBox(5);
        box.setPadding(new Insets(5));
        box.getChildren().addAll(detailTitle, nameRow, transportRow, commandRow,
                urlRow, envRow, enabledCheck, btnRow, spacer);
        VBox.setVgrow(envRow, Priority.ALWAYS);
        return box;
    }

    private HBox makeRow(String labelText, Control field) {
        HBox row = new HBox(5);
        Label label = new Label(labelText);
        label.setMinWidth(55);
        row.getChildren().addAll(label, field);
        field.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(field, Priority.ALWAYS);
        return row;
    }

    private void updateTransportFields() {
        boolean editable = selectedServer != null && !selectedServer.isBuiltin();
        McpServerConfig.TransportType type = transportBox.getValue();
        boolean isStdio = type == McpServerConfig.TransportType.STDIO;
        commandField.setDisable(!editable || !isStdio);
        urlField.setDisable(!editable || isStdio);
    }

    private HBox buildButtonPanel() {
        HBox box = new HBox(5);
        box.setAlignment(javafx.geometry.Pos.CENTER);
        Button saveBtn = new Button("保存");
        saveBtn.setOnAction(e -> saveConfig());
        Button cancelBtn = new Button("取消");
        cancelBtn.setOnAction(e -> stage.close());
        box.getChildren().addAll(saveBtn, cancelBtn);
        return box;
    }

    private void loadServerIntoForm(McpServerConfig sc) {
        selectedServer = sc;
        if (sc != null) {
            nameField.setText(sc.getName());
            transportBox.setValue(sc.getTransport());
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
                selectedServer.setTransport(transportBox.getValue());
                selectedServer.setCommand(commandField.getText().trim());
                selectedServer.setUrl(urlField.getText().trim());
                selectedServer.setEnv(parseEnv(envArea.getText()));
            }
            selectedServer.setEnabled(enabledCheck.isSelected());
            int idx = serverList.indexOf(selectedServer);
            if (idx >= 0) {
                nameList.getItems().set(idx, (selectedServer.isBuiltin() ? "[内置] " : "") + selectedServer.getName());
            }
        }
    }

    private void addServer() {
        saveFormToCurrentServer();
        int num = serverList.size() + 1;
        String name = "MCP Server " + num;
        while (nameExists(name)) { num++; name = "MCP Server " + num; }
        McpServerConfig sc = new McpServerConfig();
        sc.setName(name);
        sc.setTransport(McpServerConfig.TransportType.STDIO);
        sc.setCommand("");
        sc.setUrl("");
        sc.setEnv(new HashMap<>());
        sc.setEnabled(true);
        serverList.add(sc);
        nameList.getItems().add(name);
        nameList.getSelectionModel().select(serverList.size() - 1);
        loadServerIntoForm(sc);
    }

    private void deleteServer() {
        int idx = nameList.getSelectionModel().getSelectedIndex();
        if (idx < 0) return;
        McpServerConfig sc = serverList.get(idx);
        if (sc.isBuiltin()) {
            showAlert(Alert.AlertType.WARNING, "提示", "内置 MCP Server 无法删除");
            return;
        }
        serverList.remove(idx);
        nameList.getItems().remove(idx);
        int newIdx = Math.min(idx, serverList.size() - 1);
        nameList.getSelectionModel().select(newIdx);
        if (newIdx >= 0) {
            loadServerIntoForm(serverList.get(newIdx));
        } else {
            selectedServer = null;
            nameField.clear();
            transportBox.setValue(null);
            commandField.clear();
            urlField.clear();
            envArea.clear();
            enabledCheck.setSelected(true);
            updateFormState();
        }
    }

    private void updateFormState() {
        boolean enabled = selectedServer != null;
        boolean isBuiltin = enabled && selectedServer.isBuiltin();
        nameField.setDisable(!enabled || isBuiltin);
        transportBox.setDisable(!enabled || isBuiltin);
        commandField.setDisable(!enabled || isBuiltin);
        urlField.setDisable(!enabled || isBuiltin);
        envArea.setDisable(!enabled || isBuiltin);
        enabledCheck.setDisable(!enabled);
        testButton.setDisable(!enabled || isBuiltin);
        viewToolsBtn.setDisable(!enabled);
    }

    private boolean nameExists(String name) {
        for (McpServerConfig sc : serverList) {
            if (sc.getName().equals(name)) return true;
        }
        return false;
    }

    private void saveConfig() {
        saveFormToCurrentServer();
        for (int i = 0; i < serverList.size(); i++) {
            for (int j = i + 1; j < serverList.size(); j++) {
                if (serverList.get(i).getName().equals(serverList.get(j).getName())) {
                    showAlert(Alert.AlertType.ERROR, "错误", "名称不能重复: " + serverList.get(i).getName());
                    return;
                }
            }
        }
        for (McpServerConfig sc : serverList) {
            if (sc.getName().isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "配置不完整", "Server 名称不能为空");
                return;
            }
            if (sc.isBuiltin()) continue;
            if (sc.getTransport() == McpServerConfig.TransportType.STDIO && sc.getCommand().isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "配置不完整", "[" + sc.getName() + "] STDIO 模式下命令不能为空");
                return;
            }
            if (sc.getTransport() != McpServerConfig.TransportType.STDIO && sc.getUrl().isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "配置不完整", "[" + sc.getName() + "] SSE/Streamable 模式下 URL 不能为空");
                return;
            }
        }

        config.getMcpServers().clear();
        config.getMcpServers().addAll(serverList);
        try {
            config.save();
            saved = true;
            stage.close();
        } catch (Exception ex) {
            log.error("保存 MCP 配置失败", ex);
            showAlert(Alert.AlertType.ERROR, "错误", "保存失败: " + ex.getMessage());
        }
    }

    private void viewTools() {
        saveFormToCurrentServer();
        if (selectedServer == null) {
            showAlert(Alert.AlertType.WARNING, "提示", "请先选择一个 MCP Server");
            return;
        }
        viewToolsBtn.setDisable(true);
        viewToolsBtn.setText("查询中...");

        Task<String> task = new Task<>() {
            @Override
            protected String call() {
                McpClientManager tempManager = new McpClientManager();
                try {
                    tempManager.connectAll(List.of(selectedServer));
                    List<McpTool> tools = tempManager.listAllTools();
                    if (tools.isEmpty()) return "未发现工具。请确认 MCP Server 已正确配置并运行。";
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
            protected void succeeded() {
                viewToolsBtn.setText("查看工具");
                viewToolsBtn.setDisable(false);
                showResultDialog(getValue(), Alert.AlertType.INFORMATION);
            }
            @Override
            protected void failed() {
                viewToolsBtn.setText("查看工具");
                viewToolsBtn.setDisable(false);
                showResultDialog("查询异常: " + getException().getMessage(), Alert.AlertType.ERROR);
            }
        };
        new Thread(task).start();
    }

    private void testConnection() {
        saveFormToCurrentServer();
        if (selectedServer == null) {
            showAlert(Alert.AlertType.WARNING, "提示", "请先选择一个 MCP Server");
            return;
        }
        String validateMsg = validateServer(selectedServer);
        if (validateMsg != null) {
            showAlert(Alert.AlertType.WARNING, "配置不完整", validateMsg);
            return;
        }
        testButton.setDisable(true);
        testButton.setText("检测中...");

        Task<String> task = new Task<>() {
            @Override
            protected String call() { return doTestConnection(selectedServer); }
            @Override
            protected void succeeded() {
                testButton.setText("检测连通");
                testButton.setDisable(false);
                String result = getValue();
                showResultDialog(result, result.startsWith("连接成功")
                        ? Alert.AlertType.INFORMATION : Alert.AlertType.ERROR);
            }
            @Override
            protected void failed() {
                testButton.setText("检测连通");
                testButton.setDisable(false);
                showResultDialog("检测异常: " + stackTraceToString(getException()), Alert.AlertType.ERROR);
            }
        };
        new Thread(task).start();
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
                return lastError != null ? lastError : "连接失败：无法连接到 MCP Server，请检查命令或 URL 是否正确。";
            }
        } catch (Throwable e) {
            log.warn("MCP 检测连通失败", e);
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
            try { tempManager.disconnectAll(); } catch (Exception ignored) {}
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

    private void showResultDialog(String text, Alert.AlertType type) {
        TextArea textArea = new TextArea(text);
        textArea.setFont(javafx.scene.text.Font.font("Monospaced", 12));
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.setPrefColumnCount(60);
        textArea.setPrefRowCount(20);

        Alert alert = new Alert(type);
        alert.setTitle(type == Alert.AlertType.INFORMATION ? "检测结果" : "检测失败");
        alert.setHeaderText(null);
        alert.initOwner(stage);
        alert.getDialogPane().setContent(textArea);
        alert.showAndWait();
    }

    private static String stackTraceToString(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        java.io.PrintWriter pw = new java.io.PrintWriter(sw);
        t.printStackTrace(pw);
        return sw.toString();
    }

    private static String formatEnv(Map<String, String> env) {
        if (env == null || env.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            sb.append(entry.getKey()).append("=").append(entry.getValue()).append("\n");
        }
        return sb.toString().trim();
    }

    private static Map<String, String> parseEnv(String text) {
        Map<String, String> map = new HashMap<>();
        if (text == null || text.isBlank()) return map;
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq > 0) {
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (!key.isEmpty()) map.put(key, value);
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

    private void showAlert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type, message);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.initOwner(stage);
        alert.showAndWait();
    }
}
