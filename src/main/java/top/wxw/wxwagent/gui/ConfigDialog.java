package top.wxw.wxwagent.gui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import top.wxw.wxwagent.util.JsonUtils;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.config.ModelConfig;
import top.wxw.wxwagent.config.Protocol;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 模型配置管理对话框（JavaFX），支持添加、删除、编辑多个模型配置。
 */
@Slf4j
public class ConfigDialog {

    private final Stage stage;
    private final Config config;
    private final List<ModelConfig> modelList;
    private ModelConfig selectedModel;

    private ListView<String> nameList;
    private TextField nameField;
    private ComboBox<Protocol> protocolBox;
    private TextField modelField;
    private TextField apiKeyField;
    private TextField baseUrlField;
    private CheckBox streamCheck;
    private Button testButton;

    private boolean saved = false;

    public ConfigDialog(Config config) {
        this.config = config;
        this.modelList = new ArrayList<>();
        for (ModelConfig mc : config.getModels()) {
            modelList.add(mc.copy());
        }

        stage = new Stage();
        stage.setTitle("模型配置管理");
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setResizable(false);

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));
        root.setLeft(buildLeftPanel());
        root.setCenter(buildRightPanel());
        root.setBottom(buildButtonPanel());

        Scene scene = new Scene(root, 600, 400);
        stage.setScene(scene);

        if (!modelList.isEmpty()) {
            nameList.getSelectionModel().select(0);
            loadModelIntoForm(modelList.get(0));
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
        for (ModelConfig mc : modelList) {
            nameList.getItems().add(mc.getName());
        }
        nameList.setPrefWidth(140);
        nameList.getSelectionModel().selectedIndexProperty().addListener((obs, oldIdx, newIdx) -> {
            int idx = newIdx != null ? newIdx.intValue() : -1;
            if (idx >= 0 && idx < modelList.size()) {
                saveFormToCurrentModel();
                selectedModel = modelList.get(idx);
                loadModelIntoForm(selectedModel);
            }
        });

        Button addBtn = new Button("添加");
        addBtn.setMaxWidth(Double.MAX_VALUE);
        addBtn.setOnAction(e -> addModel());
        Button delBtn = new Button("删除");
        delBtn.setMaxWidth(Double.MAX_VALUE);
        delBtn.setOnAction(e -> deleteModel());

        GridPane btnRow = new GridPane();
        btnRow.setHgap(5);
        btnRow.add(addBtn, 0, 0);
        btnRow.add(delBtn, 1, 0);
        btnRow.getColumnConstraints().addAll(
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true),
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true)
        );

        VBox box = new VBox(5);
        TitledPane titled = new TitledPane("模型列表", nameList);
        titled.setCollapsible(false);
        box.getChildren().addAll(titled, btnRow);
        VBox.setVgrow(titled, Priority.ALWAYS);
        return box;
    }

    private VBox buildRightPanel() {
        nameField = new TextField();
        protocolBox = new ComboBox<>();
        protocolBox.getItems().addAll(Protocol.values());
        modelField = new TextField();
        apiKeyField = new TextField();
        baseUrlField = new TextField();
        streamCheck = new CheckBox("流式输出");

        testButton = new Button("检测连通");
        testButton.setOnAction(e -> testConnection());

        GridPane form = new GridPane();
        form.setHgap(5);
        form.setVgap(5);
        form.setPadding(new Insets(5));

        addRow(form, 0, "配置名称:", nameField);
        addRow(form, 1, "协议:", protocolBox);
        addRow(form, 2, "Base URL:", baseUrlField);
        addRow(form, 3, "API Key:", apiKeyField);
        addRow(form, 4, "模型名称:", modelField);
        addRow(form, 5, "流式输出:", streamCheck);
        form.add(testButton, 0, 6, 2, 1);

        // spacer
        Region spacer = new Region();
        form.add(spacer, 0, 7, 2, 1);
        GridPane.setVgrow(spacer, Priority.ALWAYS);

        TitledPane titled = new TitledPane("配置详情", form);
        titled.setCollapsible(false);
        VBox box = new VBox(titled);
        VBox.setVgrow(titled, Priority.ALWAYS);
        return box;
    }

    private void addRow(GridPane grid, int row, String labelText, Control field) {
        Label label = new Label(labelText);
        grid.add(label, 0, row);
        grid.add(field, 1, row);
        field.setMaxWidth(Double.MAX_VALUE);
        GridPane.setHgrow(field, Priority.ALWAYS);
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

    private void loadModelIntoForm(ModelConfig mc) {
        selectedModel = mc;
        if (mc != null) {
            nameField.setText(mc.getName());
            protocolBox.setValue(mc.getProtocol());
            modelField.setText(mc.getModel());
            apiKeyField.setText(mc.getApiKey());
            baseUrlField.setText(mc.getBaseUrl());
            streamCheck.setSelected(mc.isStream());
        }
        updateFormState();
    }

    private void saveFormToCurrentModel() {
        if (selectedModel != null) {
            selectedModel.setName(nameField.getText().trim());
            selectedModel.setProtocol(protocolBox.getValue());
            selectedModel.setModel(modelField.getText().trim());
            selectedModel.setApiKey(apiKeyField.getText().trim());
            selectedModel.setBaseUrl(baseUrlField.getText().trim());
            selectedModel.setStream(streamCheck.isSelected());
            int idx = modelList.indexOf(selectedModel);
            if (idx >= 0) {
                nameList.getItems().set(idx, selectedModel.getName());
            }
        }
    }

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
        nameList.getItems().add(name);
        nameList.getSelectionModel().select(modelList.size() - 1);
        loadModelIntoForm(mc);
    }

    private void deleteModel() {
        int idx = nameList.getSelectionModel().getSelectedIndex();
        if (idx < 0) return;
        if (modelList.size() <= 1) {
            showAlert(Alert.AlertType.WARNING, "提示", "至少保留一个模型配置");
            return;
        }
        modelList.remove(idx);
        nameList.getItems().remove(idx);
        int newIdx = Math.min(idx, modelList.size() - 1);
        nameList.getSelectionModel().select(newIdx);
        if (newIdx >= 0) {
            loadModelIntoForm(modelList.get(newIdx));
        } else {
            selectedModel = null;
            nameField.clear();
            protocolBox.setValue(null);
            modelField.clear();
            apiKeyField.clear();
            baseUrlField.clear();
            streamCheck.setSelected(true);
            updateFormState();
        }
    }

    private void updateFormState() {
        boolean enabled = selectedModel != null;
        nameField.setDisable(!enabled);
        protocolBox.setDisable(!enabled);
        modelField.setDisable(!enabled);
        apiKeyField.setDisable(!enabled);
        baseUrlField.setDisable(!enabled);
        streamCheck.setDisable(!enabled);
        testButton.setDisable(!enabled);
    }

    private boolean nameExists(String name) {
        for (ModelConfig mc : modelList) {
            if (mc.getName().equals(name)) return true;
        }
        return false;
    }

    private void testConnection() {
        saveFormToCurrentModel();
        if (selectedModel == null) {
            showAlert(Alert.AlertType.WARNING, "提示", "请先选择一个模型配置");
            return;
        }
        String validateMsg = validateModel(selectedModel);
        if (validateMsg != null) {
            showAlert(Alert.AlertType.WARNING, "配置不完整", validateMsg);
            return;
        }

        testButton.setDisable(true);
        testButton.setText("检测中...");
        ModelConfig mc = selectedModel.copy();

        Task<String> task = new Task<>() {
            @Override
            protected String call() { return doTestConnection(mc); }
            @Override
            protected void succeeded() {
                testButton.setText("检测连通");
                testButton.setDisable(false);
                showAlert(Alert.AlertType.INFORMATION, "检测结果", getValue());
            }
            @Override
            protected void failed() {
                testButton.setText("检测连通");
                testButton.setDisable(false);
                showAlert(Alert.AlertType.ERROR, "错误", "检测异常: " + getException().getMessage());
            }
        };
        new Thread(task).start();
    }

    private String doTestConnection(ModelConfig mc) {
        try {
            ObjectMapper mapper = JsonUtils.MAPPER;
            String endpoint = buildEndpoint(mc.getBaseUrl(), mc.getProtocol());

            String bodyStr, authHeader, authValue;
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
                            ? error.get("message").asText() : respBody;
                    return "连通失败 (" + response.code() + "): " + msg;
                }
            }
        } catch (Exception e) {
            log.warn("检测连通失败", e);
            return "连通失败: " + e.getMessage();
        }
    }

    private String buildEndpoint(String baseUrl, Protocol protocol) {
        String endpoint = baseUrl.trim();
        if (!endpoint.endsWith("/")) endpoint += "/";
        if (!endpoint.contains("/v1/") && !endpoint.endsWith("/v1")) endpoint += "v1/";
        endpoint += (protocol == Protocol.OPENAI) ? "chat/completions" : "messages";
        return endpoint;
    }

    private String validateModel(ModelConfig mc) {
        if (mc.getName().isEmpty()) return "配置名称不能为空";
        if (mc.getModel().isEmpty()) return "模型名称不能为空";
        if (mc.getApiKey().isEmpty()) return "API Key 不能为空";
        if (mc.getBaseUrl().isEmpty()) return "Base URL 不能为空";
        return null;
    }

    private void saveConfig() {
        saveFormToCurrentModel();
        for (int i = 0; i < modelList.size(); i++) {
            for (int j = i + 1; j < modelList.size(); j++) {
                if (modelList.get(i).getName().equals(modelList.get(j).getName())) {
                    showAlert(Alert.AlertType.ERROR, "错误",
                            "配置名称不能重复: " + modelList.get(i).getName());
                    return;
                }
            }
        }
        for (ModelConfig mc : modelList) {
            String msg = validateModel(mc);
            if (msg != null) {
                showAlert(Alert.AlertType.WARNING, "配置不完整",
                        "配置 [" + mc.getName() + "] " + msg);
                return;
            }
        }

        config.getModels().clear();
        config.getModels().addAll(modelList);
        if (modelList.isEmpty()) {
            config.setActiveModel("");
        } else {
            boolean exists = modelList.stream().anyMatch(m -> m.getName().equals(config.getActiveModel()));
            if (!exists) config.setActiveModel(modelList.get(0).getName());
        }
        try {
            config.save();
            saved = true;
            stage.close();
        } catch (Exception ex) {
            log.error("保存配置失败", ex);
            showAlert(Alert.AlertType.ERROR, "错误", "保存失败: " + ex.getMessage());
        }
    }

    private void showAlert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type, message);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.initOwner(stage);
        alert.showAndWait();
    }
}
