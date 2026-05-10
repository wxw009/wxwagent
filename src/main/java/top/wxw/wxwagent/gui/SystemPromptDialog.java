package top.wxw.wxwagent.gui;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import lombok.extern.slf4j.Slf4j;
import top.wxw.wxwagent.config.Config;
import top.wxw.wxwagent.config.SystemPromptConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 系统提示词管理对话框，支持添加、删除、编辑多套提示词。
 */
@Slf4j
public class SystemPromptDialog {

    private final Stage stage;
    private final Config config;
    private final List<SystemPromptConfig> promptList;
    private SystemPromptConfig selectedPrompt;

    private ListView<String> nameList;
    private TextField nameField;
    private TextArea promptArea;

    private boolean saved = false;

    public SystemPromptDialog(Config config) {
        this.config = config;
        this.promptList = new ArrayList<>();
        for (SystemPromptConfig sp : config.getSystemPrompts()) {
            SystemPromptConfig copy = new SystemPromptConfig(sp.getName(), sp.getPrompt());
            copy.setBuiltin(sp.isBuiltin());
            promptList.add(copy);
        }

        stage = new Stage();
        stage.setTitle("系统提示词管理");
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setResizable(false);

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));
        root.setLeft(buildLeftPanel());
        root.setCenter(buildRightPanel());
        root.setBottom(buildButtonPanel());

        stage.setScene(new Scene(root, 700, 420));

        if (!promptList.isEmpty()) {
            nameList.getSelectionModel().select(0);
            loadPromptIntoForm(promptList.get(0));
        } else {
            updateFormState();
        }
    }

    public Optional<Boolean> showAndWait() {
        stage.showAndWait();
        return Optional.of(saved);
    }

    private VBox buildLeftPanel() {
        nameList = new ListView<>();
        for (SystemPromptConfig sp : promptList) {
            nameList.getItems().add((sp.isBuiltin() ? "[内置] " : "") + sp.getName());
        }
        nameList.setPrefWidth(130);
        nameList.getSelectionModel().selectedIndexProperty().addListener((obs, oldIdx, newIdx) -> {
            int idx = newIdx != null ? newIdx.intValue() : -1;
            if (idx >= 0 && idx < promptList.size()) {
                saveFormToCurrentPrompt();
                selectedPrompt = promptList.get(idx);
                loadPromptIntoForm(selectedPrompt);
            }
        });

        Button addBtn = new Button("添加");
        addBtn.setMaxWidth(Double.MAX_VALUE);
        addBtn.setOnAction(e -> addPrompt());
        Button delBtn = new Button("删除");
        delBtn.setMaxWidth(Double.MAX_VALUE);
        delBtn.setOnAction(e -> deletePrompt());

        GridPane btnRow = new GridPane();
        btnRow.setHgap(5);
        btnRow.add(addBtn, 0, 0);
        btnRow.add(delBtn, 1, 0);
        btnRow.getColumnConstraints().addAll(
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true),
                new ColumnConstraints(Control.USE_COMPUTED_SIZE, Control.USE_COMPUTED_SIZE, Double.MAX_VALUE, Priority.ALWAYS, null, true)
        );

        VBox box = new VBox(5);
        TitledPane titled = new TitledPane("提示词列表", nameList);
        titled.setCollapsible(false);
        box.getChildren().addAll(titled, btnRow);
        VBox.setVgrow(titled, Priority.ALWAYS);
        return box;
    }

    private VBox buildRightPanel() {
        Label detailTitle = new Label("提示词详情");
        detailTitle.setFont(javafx.scene.text.Font.font("Monospaced", 13));
        detailTitle.setPadding(new Insets(0, 0, 4, 0));

        HBox nameRow = makeRow("名称:", nameField = new TextField());

        promptArea = new TextArea();
        promptArea.setPromptText("输入系统提示词内容...");
        promptArea.setPrefRowCount(14);
        promptArea.setWrapText(true);
        HBox promptRow = makeRow("内容:", promptArea);
        VBox.setVgrow(promptRow, Priority.ALWAYS);

        VBox box = new VBox(5);
        box.getChildren().addAll(detailTitle, nameRow, promptRow);
        VBox.setVgrow(promptRow, Priority.ALWAYS);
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

    private void loadPromptIntoForm(SystemPromptConfig sp) {
        selectedPrompt = sp;
        if (sp != null) {
            nameField.setText(sp.getName());
            promptArea.setText(sp.getPrompt());
        }
        updateFormState();
    }

    private void saveFormToCurrentPrompt() {
        if (selectedPrompt != null && !selectedPrompt.isBuiltin()) {
            selectedPrompt.setName(nameField.getText().trim());
            selectedPrompt.setPrompt(promptArea.getText());
            int idx = promptList.indexOf(selectedPrompt);
            if (idx >= 0) {
                nameList.getItems().set(idx, selectedPrompt.getName());
            }
        }
    }

    private void addPrompt() {
        saveFormToCurrentPrompt();
        int num = promptList.size() + 1;
        String name = "提示词 " + num;
        while (nameExists(name)) {
            num++;
            name = "提示词 " + num;
        }
        SystemPromptConfig sp = new SystemPromptConfig(name, "");
        promptList.add(sp);
        nameList.getItems().add(name);
        nameList.getSelectionModel().select(promptList.size() - 1);
        loadPromptIntoForm(sp);
    }

    private void deletePrompt() {
        int idx = nameList.getSelectionModel().getSelectedIndex();
        if (idx < 0) return;
        if (promptList.get(idx).isBuiltin()) {
            showAlert(Alert.AlertType.WARNING, "提示", "内置提示词无法删除");
            return;
        }
        promptList.remove(idx);
        nameList.getItems().remove(idx);
        int newIdx = Math.min(idx, promptList.size() - 1);
        nameList.getSelectionModel().select(newIdx);
        if (newIdx >= 0) {
            loadPromptIntoForm(promptList.get(newIdx));
        } else {
            selectedPrompt = null;
            nameField.clear();
            promptArea.clear();
            updateFormState();
        }
    }

    private void updateFormState() {
        boolean enabled = selectedPrompt != null;
        boolean isBuiltin = enabled && selectedPrompt.isBuiltin();
        nameField.setDisable(!enabled || isBuiltin);
        promptArea.setDisable(!enabled || isBuiltin);
    }

    private boolean nameExists(String name) {
        for (SystemPromptConfig sp : promptList) {
            if (sp.getName().equals(name)) return true;
        }
        return false;
    }

    private void saveConfig() {
        saveFormToCurrentPrompt();
        for (int i = 0; i < promptList.size(); i++) {
            for (int j = i + 1; j < promptList.size(); j++) {
                if (promptList.get(i).getName().equals(promptList.get(j).getName())) {
                    showAlert(Alert.AlertType.ERROR, "错误",
                            "名称不能重复: " + promptList.get(i).getName());
                    return;
                }
            }
        }
        for (SystemPromptConfig sp : promptList) {
            if (sp.isBuiltin()) continue;
            if (sp.getName().isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "配置不完整",
                        "提示词名称不能为空");
                return;
            }
        }

        config.getSystemPrompts().clear();
        config.getSystemPrompts().addAll(promptList);
        try {
            config.save();
            saved = true;
            stage.close();
        } catch (Exception ex) {
            log.error("保存提示词配置失败", ex);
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
