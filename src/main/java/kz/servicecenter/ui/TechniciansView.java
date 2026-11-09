package kz.servicecenter.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.model.Technician;
import kz.servicecenter.service.TechnicianService;
import java.util.function.Function;

public final class TechniciansView extends BorderPane {
    private final TechnicianService service;
    private final TableView<Technician> table = new TableView<>();
    private final TextField name = new TextField();
    private final TextField phone = new TextField();
    private final TextField specialization = new TextField();
    private final Label formTitle = new Label();
    private final Label message = new Label();
    private final Button create = new Button("Новый мастер");
    private final Button save = new Button("Добавить мастера");
    private final Button cancel = new Button("Отменить правки");
    private final GridPane form = new GridPane();
    private Technician editing;
    private boolean reloading;
    private boolean waitingForRefresh;

    public TechniciansView(TechnicianService service) {
        this.service = service;
        setPadding(new Insets(16));
        setPrefSize(720, 550);
        var title = new Label("Мастера");
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold;");
        create.setOnAction(event -> {
            table.getSelectionModel().clearSelection();
            fillForm(null);
            setMessage("", false);
            name.requestFocus();
        });
        var refresh = new Button("Обновить список");
        refresh.setOnAction(event -> {
            long selectedId = editing == null ? 0 : editing.id();
            try {
                reload(selectedId);
                setMessage(selectedId > 0 && editing == null ? "Мастер больше не найден в справочнике." : "", false);
            } catch (RuntimeException e) { showError(e); }
        });
        var header = new VBox(10, title, new HBox(10, create, refresh));
        header.setPadding(new Insets(0, 0, 12, 0));
        setTop(header);
        table.setId("technicians-table");
        column("№", technician -> Long.toString(technician.id()), 50);
        column("Имя", Technician::name, 180);
        column("Телефон", Technician::phone, 170);
        column("Специализация", Technician::specialization, 200);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("Мастеров пока нет. Добавьте первого мастера ниже."));
        table.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            if (reloading) return;
            fillForm(selected);
            setMessage("", false);
        });
        setCenter(table);

        name.setId("technician-name");
        phone.setId("technician-phone");
        specialization.setId("technician-specialization");
        specialization.setPromptText("Например: ремонт ноутбуков");
        name.textProperty().addListener((observable, previous, value) -> updateCancelButton());
        phone.textProperty().addListener((observable, previous, value) -> updateCancelButton());
        specialization.textProperty().addListener((observable, previous, value) -> updateCancelButton());
        message.setId("technician-message");
        message.setWrapText(true);
        save.setOnAction(event -> saveTechnician());
        cancel.setOnAction(event -> {
            fillForm(editing);
            setMessage("", false);
        });
        form.setHgap(12);
        form.setVgap(10);
        form.addRow(0, new Label("Имя мастера"), name);
        form.addRow(1, new Label("Телефон"), phone);
        form.addRow(2, new Label("Специализация"), specialization);
        GridPane.setHgrow(name, Priority.ALWAYS);
        GridPane.setHgrow(phone, Priority.ALWAYS);
        GridPane.setHgrow(specialization, Priority.ALWAYS);
        var hint = new Label("Все поля обязательны. Выберите мастера в таблице для редактирования.");
        hint.setWrapText(true);
        var footer = new VBox(10, formTitle, hint, form, new FlowPane(10, 10, save, cancel), message);
        footer.setPadding(new Insets(16, 0, 0, 0));
        setBottom(footer);
        fillForm(null);
        reload(0);
    }

    private void column(String title, Function<Technician, String> value, double width) {
        var column = new TableColumn<Technician, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }

    private void fillForm(Technician technician) {
        editing = technician;
        formTitle.setText(technician == null ? "Новый мастер" : "Данные мастера №" + technician.id());
        save.setText(technician == null ? "Добавить мастера" : "Сохранить изменения");
        name.setText(technician == null ? "" : technician.name());
        phone.setText(technician == null ? "" : technician.phone());
        specialization.setText(technician == null ? "" : technician.specialization());
        updateCancelButton();
    }

    private void saveTechnician() {
        boolean adding = editing == null;
        Technician saved;
        try {
            saved = adding ? service.addTechnician(name.getText(), phone.getText(), specialization.getText())
                    : service.updateTechnician(editing, name.getText(), phone.getText(), specialization.getText());
        } catch (RuntimeException e) {
            showError(e); // Сохраняем текст и исходный снимок мастера для проверки конфликта правок.
            return;
        }
        // Сохранение уже состоялось: даже при ошибке перечитывания повторный INSERT недопустим.
        fillForm(saved);
        try {
            reload(saved.id());
            setMessage((adding ? "Мастер добавлен: " : "Изменения сохранены: ") + saved.name(), false);
        } catch (RuntimeException e) {
            setWaitingForRefresh(true);
            e.printStackTrace();
            setMessage("Данные мастера сохранены, но список не обновился. Нажмите «Обновить список».", true);
        }
    }

    private void reload(long selectedId) {
        var technicians = service.getTechnicians();
        var selected = technicians.stream().filter(technician -> technician.id() == selectedId).findFirst().orElse(null);
        reloading = true;
        try {
            table.getSelectionModel().clearSelection();
            table.setItems(FXCollections.observableArrayList(technicians));
            if (selected != null) table.getSelectionModel().select(selected);
        } finally { reloading = false; }
        setWaitingForRefresh(false);
        fillForm(selected);
    }

    private void setWaitingForRefresh(boolean waiting) {
        waitingForRefresh = waiting;
        table.setDisable(waiting);
        form.setDisable(waiting);
        create.setDisable(waiting);
        save.setDisable(waiting);
        updateCancelButton();
    }

    private void updateCancelButton() {
        boolean changed = !name.getText().equals(editing == null ? "" : editing.name())
                || !phone.getText().equals(editing == null ? "" : editing.phone())
                || !specialization.getText().equals(editing == null ? "" : editing.specialization());
        cancel.setDisable(waitingForRefresh || !changed);
    }

    private void showError(RuntimeException error) {
        if (!(error instanceof IllegalArgumentException || error instanceof IllegalStateException)) error.printStackTrace();
        setMessage(error.getMessage(), true);
    }

    private void setMessage(String text, boolean error) {
        message.setText(text);
        message.setStyle(error ? "-fx-text-fill: #b42318;" : "-fx-text-fill: #166534;");
    }
}
