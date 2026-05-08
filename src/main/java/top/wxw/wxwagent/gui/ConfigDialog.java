package top.wxw.wxwagent.gui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.config.ModelConfig;
import top.wxw.wxwagent.config.Protocol;
import lombok.extern.slf4j.Slf4j;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 模型配置管理对话框，支持添加、删除、编辑多个模型配置。
 */
@Slf4j
public class ConfigDialog extends JDialog {

    private final Config config;
    private final List<ModelConfig> modelList;
    private ModelConfig selectedModel;

    private JList<String> nameList;
    private DefaultListModel<String> nameListModel;
    private JTextField nameField;
    private JComboBox<Protocol> protocolBox;
    private JTextField modelField;
    private JTextField apiKeyField;
    private JTextField baseUrlField;
    private JCheckBox streamCheck;
    private JButton testButton;

    private boolean saved = false;

    public ConfigDialog(JFrame parent, Config config) {
        super(parent, "模型配置管理", true);
        this.config = config;
        this.modelList = new ArrayList<>();
        for (ModelConfig mc : config.getModels()) {
            modelList.add(mc.copy());
        }

        setSize(600, 400);
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout(10, 10));
        ((JPanel) getContentPane()).setBorder(new EmptyBorder(10, 10, 10, 10));

        add(createLeftPanel(), BorderLayout.WEST);
        add(createRightPanel(), BorderLayout.CENTER);
        add(createButtonPanel(), BorderLayout.SOUTH);

        if (!modelList.isEmpty()) {
            nameList.setSelectedIndex(0);
            loadModelIntoForm(modelList.get(0));
        } else {
            updateFormState();
        }
    }

    /** 创建左侧模型列表面板。 */
    private JPanel createLeftPanel() {
        nameListModel = new DefaultListModel<>();
        for (ModelConfig mc : modelList) {
            nameListModel.addElement(mc.getName());
        }
        nameList = new JList<>(nameListModel);
        nameList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        nameList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = nameList.getSelectedIndex();
                if (idx >= 0 && idx < modelList.size()) {
                    saveFormToCurrentModel();
                    selectedModel = modelList.get(idx);
                    loadModelIntoForm(selectedModel);
                }
            }
        });

        JScrollPane scroll = new JScrollPane(nameList);
        scroll.setPreferredSize(new Dimension(140, 0));

        JButton addBtn = new JButton("添加");
        addBtn.addActionListener(e -> addModel());
        JButton delBtn = new JButton("删除");
        delBtn.addActionListener(e -> deleteModel());

        JPanel btnPanel = new JPanel(new GridLayout(1, 2, 5, 0));
        btnPanel.add(addBtn);
        btnPanel.add(delBtn);

        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createTitledBorder("模型列表"));
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(btnPanel, BorderLayout.SOUTH);
        return panel;
    }

    /** 创建右侧配置表单面板。 */
    private JPanel createRightPanel() {
        nameField = new JTextField(20);
        protocolBox = new JComboBox<>(Protocol.values());
        modelField = new JTextField(20);
        apiKeyField = new JTextField(20);
        baseUrlField = new JTextField(20);
        streamCheck = new JCheckBox("流式输出");

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder("配置详情"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(5, 5, 5, 5);
        gbc.fill = GridBagConstraints.HORIZONTAL;

        addRow(panel, gbc, 0, "配置名称:", nameField);
        addRow(panel, gbc, 1, "协议:", protocolBox);
        addRow(panel, gbc, 2, "Base URL:", baseUrlField);
        addRow(panel, gbc, 3, "API Key:", apiKeyField);
        addRow(panel, gbc, 4, "模型名称:", modelField);
        addRow(panel, gbc, 5, "流式输出:", streamCheck);

        testButton = new JButton("检测连通");
        testButton.addActionListener(e -> testConnection());

        gbc.gridx = 0;
        gbc.gridy = 6;
        gbc.gridwidth = 2;
        gbc.weighty = 0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.anchor = GridBagConstraints.WEST;
        panel.add(testButton, gbc);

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
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1;
        panel.add(field, gbc);
    }

    /** 创建底部按钮面板。 */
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

    /** 将模型数据加载到右侧表单。 */
    private void loadModelIntoForm(ModelConfig mc) {
        selectedModel = mc;
        if (mc != null) {
            nameField.setText(mc.getName());
            protocolBox.setSelectedItem(mc.getProtocol());
            modelField.setText(mc.getModel());
            apiKeyField.setText(mc.getApiKey());
            baseUrlField.setText(mc.getBaseUrl());
            streamCheck.setSelected(mc.isStream());
        }
        updateFormState();
    }

    /** 将表单数据保存到当前选中的模型对象。 */
    private void saveFormToCurrentModel() {
        if (selectedModel != null) {
            selectedModel.setName(nameField.getText().trim());
            selectedModel.setProtocol((Protocol) protocolBox.getSelectedItem());
            selectedModel.setModel(modelField.getText().trim());
            selectedModel.setApiKey(apiKeyField.getText().trim());
            selectedModel.setBaseUrl(baseUrlField.getText().trim());
            selectedModel.setStream(streamCheck.isSelected());
            int idx = modelList.indexOf(selectedModel);
            if (idx >= 0) {
                nameListModel.set(idx, selectedModel.getName());
            }
        }
    }

    /** 添加一个新的模型配置。 */
    private void addModel() {
        saveFormToCurrentModel();
        int num = modelList.size() + 1;
        String name = "新配置 " + num;
        while (nameExists(name)) {
            num++;
            name = "新配置 " + num;
        }
        ModelConfig mc = new ModelConfig();
        mc.setName(name);
        mc.setProtocol(Protocol.OPENAI);
        modelList.add(mc);
        nameListModel.addElement(name);
        nameList.setSelectedIndex(modelList.size() - 1);
        loadModelIntoForm(mc);
    }

    /** 删除当前选中的模型配置，至少保留一条。 */
    private void deleteModel() {
        int idx = nameList.getSelectedIndex();
        if (idx < 0) {
            return;
        }
        if (modelList.size() <= 1) {
            JOptionPane.showMessageDialog(this, "至少保留一个模型配置", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        modelList.remove(idx);
        nameListModel.remove(idx);
        int newIdx = Math.min(idx, modelList.size() - 1);
        nameList.setSelectedIndex(newIdx);
        if (newIdx >= 0) {
            loadModelIntoForm(modelList.get(newIdx));
        } else {
            selectedModel = null;
            nameField.setText("");
            protocolBox.setSelectedIndex(0);
            modelField.setText("");
            apiKeyField.setText("");
            baseUrlField.setText("");
            streamCheck.setSelected(true);
            updateFormState();
        }
    }

    /** 根据当前是否有选中模型来启用或禁用右侧表单。 */
    private void updateFormState() {
        boolean enabled = selectedModel != null;
        nameField.setEnabled(enabled);
        protocolBox.setEnabled(enabled);
        modelField.setEnabled(enabled);
        apiKeyField.setEnabled(enabled);
        baseUrlField.setEnabled(enabled);
        streamCheck.setEnabled(enabled);
        testButton.setEnabled(enabled);
    }

    /** 检查配置名称是否已存在。 */
    private boolean nameExists(String name) {
        for (ModelConfig mc : modelList) {
            if (mc.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 检测当前配置是否能连通 API。 */
    private void testConnection() {
        saveFormToCurrentModel();
        if (selectedModel == null) {
            JOptionPane.showMessageDialog(this, "请先选择一个模型配置", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String validateMsg = validateModel(selectedModel);
        if (validateMsg != null) {
            JOptionPane.showMessageDialog(this, validateMsg, "配置不完整", JOptionPane.WARNING_MESSAGE);
            return;
        }

        testButton.setEnabled(false);
        testButton.setText("检测中...");
        ModelConfig mc = selectedModel.copy();
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() {
                return doTestConnection(mc);
            }

            @Override
            protected void done() {
                testButton.setText("检测连通");
                testButton.setEnabled(true);
                try {
                    String result = get();
                    JOptionPane.showMessageDialog(ConfigDialog.this, result, "检测结果", JOptionPane.INFORMATION_MESSAGE);
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(ConfigDialog.this, "检测异常: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        worker.execute();
    }

    private String doTestConnection(ModelConfig mc) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            String endpoint = buildEndpoint(mc.getBaseUrl(), mc.getProtocol());

            String bodyStr;
            String authHeader;
            String authValue;

            if (mc.getProtocol() == Protocol.OPENAI) {
                ArrayNode messages = mapper.createArrayNode();
                messages.add(mapper.createObjectNode().put("role", "user").put("content", "hi"));
                ObjectNode reqBody = mapper.createObjectNode();
                reqBody.put("model", mc.getModel());
                reqBody.set("messages", messages);
                bodyStr = reqBody.toString();
                authHeader = "Authorization";
                authValue = "Bearer " + mc.getApiKey();
            } else {
                ArrayNode messages = mapper.createArrayNode();
                messages.add(mapper.createObjectNode().put("role", "user").put("content", "hi"));
                ObjectNode reqBody = mapper.createObjectNode();
                reqBody.put("model", mc.getModel());
                reqBody.put("max_tokens", 10);
                reqBody.set("messages", messages);
                bodyStr = reqBody.toString();
                authHeader = "x-api-key";
                authValue = mc.getApiKey();
            }

            Request.Builder builder = new Request.Builder()
                    .url(endpoint)
                    .header("Content-Type", "application/json")
                    .header(authHeader, authValue)
                    .post(RequestBody.create(bodyStr, MediaType.get("application/json; charset=utf-8")));

            if (mc.getProtocol() == Protocol.ANTHROPIC) {
                builder.header("anthropic-version", "2023-06-01");
            }

            OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .readTimeout(Duration.ofSeconds(30))
                    .build();

            try (Response response = client.newCall(builder.build()).execute()) {
                String respBody = response.body() != null ? response.body().string() : "";
                if (response.code() == 200) {
                    return "连通成功！API 响应正常。";
                } else {
                    JsonNode root = mapper.readTree(respBody);
                    JsonNode error = root.get("error");
                    String msg = error != null && error.get("message") != null
                            ? error.get("message").asText()
                            : respBody;
                    return "连通失败 (" + response.code() + "): " + msg;
                }
            }
        } catch (Exception e) {
            log.warn( "检测连通失败", e);
            return "连通失败: " + e.getMessage();
        }
    }

    private String buildEndpoint(String baseUrl, Protocol protocol) {
        String endpoint = baseUrl.trim();
        if (!endpoint.endsWith("/")) {
            endpoint += "/";
        }
        if (!endpoint.contains("/v1/") && !endpoint.endsWith("/v1")) {
            endpoint += "v1/";
        }
        endpoint += (protocol == Protocol.OPENAI) ? "chat/completions" : "messages";
        return endpoint;
    }

    /** 校验单个模型配置的字段完整性。 */
    private String validateModel(ModelConfig mc) {
        if (mc.getName().isEmpty()) return "配置名称不能为空";
        if (mc.getModel().isEmpty()) return "模型名称不能为空";
        if (mc.getApiKey().isEmpty()) return "API Key 不能为空";
        if (mc.getBaseUrl().isEmpty()) return "Base URL 不能为空";
        return null;
    }

    /** 保存所有配置到磁盘。 */
    private void saveConfig() {
        saveFormToCurrentModel();
        // 校验名称唯一性
        for (int i = 0; i < modelList.size(); i++) {
            for (int j = i + 1; j < modelList.size(); j++) {
                if (modelList.get(i).getName().equals(modelList.get(j).getName())) {
                    JOptionPane.showMessageDialog(this,
                            "配置名称不能重复: " + modelList.get(i).getName(),
                            "错误", JOptionPane.ERROR_MESSAGE);
                    return;
                }
            }
        }
        // 校验字段完整性
        for (ModelConfig mc : modelList) {
            String msg = validateModel(mc);
            if (msg != null) {
                JOptionPane.showMessageDialog(this,
                        "配置 [" + mc.getName() + "] " + msg,
                        "配置不完整", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        config.getModels().clear();
        config.getModels().addAll(modelList);
        if (modelList.isEmpty()) {
            config.setActiveModel("");
        } else {
            boolean exists = modelList.stream().anyMatch(m -> m.getName().equals(config.getActiveModel()));
            if (!exists) {
                config.setActiveModel(modelList.get(0).getName());
            }
        }
        try {
            config.save();
            saved = true;
            dispose();
        } catch (Exception ex) {
            log.error( "保存配置失败", ex);
            JOptionPane.showMessageDialog(this, "保存失败: " + ex.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** 返回是否成功保存。 */
    public boolean isSaved() {
        return saved;
    }
}
