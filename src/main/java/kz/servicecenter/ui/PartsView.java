package kz.servicecenter.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.model.Money;
import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.model.PartFilter;
import kz.servicecenter.service.PartService;
import java.math.BigDecimal;
import java.util.function.Function;
import java.util.function.Predicate;

/** Справочник цен; изменение детали не меняет уже записанные позиции заказов. */
public final class PartsView extends BorderPane {
    private final PartService service;
    private final TableView<Part> table = new TableView<>();
    private final ObservableList<Part> allParts = FXCollections.observableArrayList();
    private final FilteredList<Part> filteredParts = new FilteredList<>(allParts);
    private final TextField search = new TextField();
    private final TextField sku = new TextField();
    private final TextField name = new TextField();
    private final TextField price = new TextField();
    private final ComboBox<CategoryOption> categoryFilter = new ComboBox<>();
    private final ComboBox<PartCategory> category = new ComboBox<>();
    private final Label count = new Label();
    private final Label formTitle = new Label();
    private final Label message = new Label();
    private final GridPane form = new GridPane();
    private final Button create = new Button("Новое комплектующее");
    private final Button save = new Button("Добавить комплектующее");
    private final Button cancel = new Button("Отменить правки");
    private Part editing;
    private boolean reloading;
    private boolean waitingForRefresh;
    private record CategoryOption(PartCategory category) {
        @Override public String toString() { return category == null ? "Все категории" : category.toString(); }
    }

    public PartsView(PartService service) {
        this.service = service;
        setPadding(new Insets(16));
        setPrefSize(1050, 720);
        var title = new Label("Комплектующие");
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold;");
        search.setId("part-search");
        search.setPromptText("Артикул или название");
        search.setAccessibleText("Артикул или название");
        search.textProperty().addListener((observable, previous, value) -> applySearch());
        categoryFilter.setId("part-category-filter");
        categoryFilter.setAccessibleText("Фильтр по категории");
        categoryFilter.getItems().add(new CategoryOption(null));
        for (var value : PartCategory.values()) categoryFilter.getItems().add(new CategoryOption(value));
        categoryFilter.getSelectionModel().selectFirst();
        categoryFilter.valueProperty().addListener((observable, previous, value) -> applySearch());
        var clear = new Button("Сбросить фильтры");
        clear.setId("part-clear-filters");
        clear.disableProperty().bind(search.disabledProperty());
        clear.setOnAction(event -> { search.clear(); categoryFilter.getSelectionModel().selectFirst(); search.requestFocus(); });
        HBox.setHgrow(search, Priority.ALWAYS);
        create.setOnAction(event -> {
            table.getSelectionModel().clearSelection();
            fillForm(null);
            setMessage("", false);
            sku.requestFocus();
        });
        var refresh = new Button("Обновить список");
        refresh.setOnAction(event -> {
            long id = editing == null ? 0 : editing.id();
            try {
                reload(id, false);
                setMessage(id > 0 && editing == null ? "Комплектующее не видно в текущем списке." : "", false);
            } catch (RuntimeException e) { showError(e); }
        });
        var header = new VBox(10, title, new FlowPane(10, 10, create, refresh), new HBox(10, search, categoryFilter, clear), count);
        header.setPadding(new Insets(0, 0, 12, 0));
        setTop(header);
        table.setId("parts-table");
        column("Артикул", Part::sku, 170);
        column("Название", Part::name, 350);
        column("Категория", part -> part.category().toString(), 220);
        var priceColumn = new TableColumn<Part, BigDecimal>("Цена за единицу");
        priceColumn.setCellValueFactory(cell -> new javafx.beans.property.ReadOnlyObjectWrapper<>(cell.getValue().unitPrice()));
        priceColumn.setCellFactory(column -> new TableCell<>() {
            @Override protected void updateItem(BigDecimal value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : Money.format(value));
            }
        });
        priceColumn.setPrefWidth(170);
        table.getColumns().add(priceColumn);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        var sorted = new SortedList<>(filteredParts);
        sorted.comparatorProperty().bind(table.comparatorProperty());
        table.setItems(sorted);
        table.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            if (reloading) return;
            fillForm(selected);
            setMessage("", false);
        });
        setCenter(table);
        sku.setId("part-sku");
        name.setId("part-name");
        price.setId("part-price");
        category.setId("part-category");
        category.setAccessibleText("Категория комплектующего");
        category.getItems().setAll(PartCategory.values());
        category.setMaxWidth(Double.MAX_VALUE);
        category.valueProperty().addListener((observable, previous, value) -> updateCancelButton());
        GridPane.setHgrow(category, Priority.ALWAYS);
        price.setPromptText("Например: 1500,50");
        sku.setPromptText("Например: SSD-512");
        for (var field : new TextField[]{sku, name, price}) {
            field.textProperty().addListener((observable, previous, value) -> updateCancelButton());
            GridPane.setHgrow(field, Priority.ALWAYS);
        }
        form.setHgap(12);
        form.setVgap(10);
        var labels = new ColumnConstraints();
        labels.setMinWidth(Region.USE_PREF_SIZE);
        var inputs = new ColumnConstraints();
        inputs.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().setAll(labels, inputs);
        form.addRow(0, new Label("Артикул"), sku);
        form.addRow(1, new Label("Название"), name);
        form.addRow(2, new Label("Цена за единицу"), price);
        form.addRow(3, new Label("Категория"), category);
        save.setId("part-save");
        create.setId("part-create");
        cancel.setId("part-cancel");
        save.setOnAction(event -> savePart());
        cancel.setOnAction(event -> { fillForm(editing); setMessage("", false); });
        message.setId("part-message");
        message.setWrapText(true);
        var hint = new Label("Все поля обязательны. Цены уже добавленных в заказы комплектующих сохраняются.");
        hint.setWrapText(true);
        var footer = new VBox(10, formTitle, hint, form, new FlowPane(10, 10, save, cancel), message);
        footer.setPadding(new Insets(16, 0, 0, 0));
        setBottom(footer);
        fillForm(null);
        reload(0, false);
    }

    private void column(String title, Function<Part, String> value, double width) {
        var column = new TableColumn<Part, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }

    private void fillForm(Part part) {
        editing = part;
        formTitle.setText(part == null ? "Новое комплектующее" : "Комплектующее №" + part.id());
        save.setText(part == null ? "Добавить комплектующее" : "Сохранить изменения");
        sku.setText(part == null ? "" : part.sku());
        name.setText(part == null ? "" : part.name());
        price.setText(part == null ? "" : Money.format(part.unitPrice()));
        category.setValue(part == null ? PartCategory.OTHER : part.category());
        updateCancelButton();
    }

    private void savePart() {
        if (waitingForRefresh) return;
        Part saved;
        try {
            String input = price.getText().strip();
            if (!input.matches("[0-9]+([.,][0-9]{1,2})?")) {
                throw new IllegalArgumentException("Введите неотрицательную цену, не более двух знаков после запятой.");
            }
            var amount = new BigDecimal(input.replace(',', '.'));
            saved = editing == null ? service.addPart(sku.getText(), name.getText(), amount, category.getValue())
                    : service.updatePart(editing, sku.getText(), name.getText(), amount, category.getValue());
        } catch (RuntimeException e) { showError(e); return; }
        fillForm(saved);
        try {
            reload(saved.id(), true);
            setMessage("Комплектующее сохранено: " + saved.sku(), false);
        } catch (RuntimeException e) {
            setWaitingForRefresh(true);
            e.printStackTrace();
            setMessage("Комплектующее сохранено, но список не обновился. Нажмите «Обновить список».", true);
        }
    }

    private Predicate<Part> searchPredicate() {
        return new PartFilter(search.getText(), categoryFilter.getValue() == null ? null : categoryFilter.getValue().category());
    }

    private void reload(long selectedId, boolean revealSaved) {
        var parts = service.getParts();
        reloading = true;
        try {
            table.getSelectionModel().clearSelection();
            var predicate = searchPredicate();
            if (revealSaved && parts.stream().anyMatch(part -> part.id() == selectedId && !predicate.test(part))) {
                search.clear();
                categoryFilter.getSelectionModel().selectFirst();
            }
            filteredParts.setPredicate(searchPredicate());
            allParts.setAll(parts);
            table.getItems().stream().filter(part -> part.id() == selectedId).findFirst()
                    .ifPresent(part -> table.getSelectionModel().select(part));
        } finally { reloading = false; }
        setWaitingForRefresh(false);
        fillForm(table.getSelectionModel().getSelectedItem());
        updateCount();
        if (editing != null) table.scrollTo(editing);
    }

    private void applySearch() {
        if (reloading || waitingForRefresh) return;
        Part selected = table.getSelectionModel().getSelectedItem();
        reloading = true;
        try {
            table.getSelectionModel().clearSelection();
            filteredParts.setPredicate(searchPredicate());
            if (selected != null) table.getItems().stream().filter(part -> part.id() == selected.id()).findFirst()
                    .ifPresent(part -> table.getSelectionModel().select(part));
        } finally { reloading = false; }
        if (selected != null && table.getSelectionModel().getSelectedItem() == null) {
            fillForm(null);
            setMessage("", false);
        }
        updateCount();
    }

    private void updateCount() {
        count.setText("Показано: " + filteredParts.size() + " из " + allParts.size());
        table.setPlaceholder(new Label(allParts.isEmpty() ? "Комплектующих пока нет. Добавьте первое комплектующее ниже."
                : "Комплектующие не найдены. Измените поиск или категорию."));
    }

    private void setWaitingForRefresh(boolean waiting) {
        waitingForRefresh = waiting;
        table.setDisable(waiting);
        search.setDisable(waiting);
        categoryFilter.setDisable(waiting);
        form.setDisable(waiting);
        create.setDisable(waiting);
        save.setDisable(waiting);
        updateCancelButton();
    }

    private void updateCancelButton() {
        boolean changed = !sku.getText().equals(editing == null ? "" : editing.sku())
                || !name.getText().equals(editing == null ? "" : editing.name())
                || !price.getText().equals(editing == null ? "" : Money.format(editing.unitPrice()))
                || category.getValue() != (editing == null ? PartCategory.OTHER : editing.category());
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
