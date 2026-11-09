package kz.servicecenter.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.model.*;
import kz.servicecenter.service.RepairOrderService;
import kz.servicecenter.service.PartService;
import javafx.util.StringConverter;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

public final class OrderItemsView extends BorderPane {
    private final RepairOrderService service;
    private final long orderId;
    private final PartService partService;
    private final ComboBox<Part> catalog = new ComboBox<>();
    private final TextField catalogSearch = new TextField();
    private List<Part> allParts = List.of();
    private final Button manual = new Button("Ввести вручную");
    private boolean updatingCatalog;
    private final TableView<OrderItem> table = new TableView<>();
    private final ComboBox<ItemType> type = new ComboBox<>(FXCollections.observableArrayList(ItemType.values()));
    private final TextField name = new TextField();
    private final TextField quantity = new TextField("1");
    private final TextField price = new TextField();
    private final Button add = new Button("Добавить позицию");
    private final Button remove = new Button("Удалить выбранную позицию");
    private final Label heading = new Label();
    private final Label totals = new Label();
    private final Label message = new Label();
    private final GridPane form = new GridPane();
    private RepairOrder order;

    public OrderItemsView(RepairOrderService service, long orderId) {
        this(service, orderId, null);
    }

    public OrderItemsView(RepairOrderService service, long orderId, PartService partService) {
        this.service = service;
        this.orderId = orderId;
        this.partService = partService;
        setPadding(new Insets(16));
        setPrefSize(850, 560);
        heading.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");
        var refresh = new Button("Обновить карточку");
        refresh.setOnAction(event -> {
            try { reload(); message.setText(""); }
            catch (RuntimeException e) { lockEditing(); showError(e); }
        });
        var header = new VBox(10, heading, refresh);
        header.setPadding(new Insets(0, 0, 12, 0));
        setTop(header);
        column("Тип", item -> item.type().toString(), 100);
        column("Название", OrderItem::name, 300);
        column("Количество", item -> Integer.toString(item.quantity()), 100);
        column("Цена за единицу", item -> Money.format(item.unitPrice()), 150);
        column("Сумма", item -> Money.format(item.calculateTotal()), 130);
        table.setPlaceholder(new Label("Добавьте выполненные работы и использованные комплектующие."));
        table.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> updateRemoveButton());
        setCenter(table);

        type.setValue(ItemType.SERVICE);
        type.setId("item-type");
        name.setId("item-name");
        quantity.setId("item-quantity");
        price.setId("item-price");
        name.setPromptText("Например: диагностика или SSD 512 ГБ");
        price.setPromptText("Например: 1500,50");
        quantity.setPrefColumnCount(6);
        form.setHgap(12);
        form.setVgap(10);
        form.addRow(0, new Label("Тип"), type, new Label("Название"), name);
        form.addRow(1, new Label("Количество"), quantity, new Label("Цена за единицу"), price);
        catalog.setId("part-catalog");
        catalog.setEditable(false);
        catalog.setMaxWidth(Double.MAX_VALUE);
        catalogSearch.setId("part-catalog-search");
        catalogSearch.setPromptText("Артикул или название");
        catalogSearch.setAccessibleText("Артикул или название");
        catalogSearch.textProperty().addListener((observable, previous, value) -> filterCatalog(catalog.getValue()));
        catalog.setConverter(new StringConverter<>() {
            @Override public String toString(Part part) {
                return part == null ? "" : part.sku() + " — " + part.name() + " — " + Money.format(part.unitPrice());
            }
            @Override public Part fromString(String text) { return null; }
        });
        catalog.valueProperty().addListener((observable, previous, selected) -> {
            if (updatingCatalog) return;
            if (selected != null && type.getValue() == ItemType.PART) {
                name.setText(selected.name());
                price.setText(Money.format(selected.unitPrice()));
            }
            updateCatalogControls();
        });
        type.valueProperty().addListener((observable, previous, selected) -> {
            if (selected != ItemType.PART && catalog.getValue() != null) {
                catalog.setValue(null);
                name.clear();
                price.clear();
            }
            updateCatalogControls();
        });
        manual.setOnAction(event -> {
            catalog.setValue(null);
            updateCatalogControls();
            name.requestFocus();
        });
        if (partService != null) {
            var catalogRow = new HBox(10, catalog, manual);
            HBox.setHgrow(catalog, Priority.ALWAYS);
            form.add(new Label("Поиск комплектующего"), 0, 2);
            form.add(catalogSearch, 1, 2, 3, 1);
            form.add(new Label("Из справочника"), 0, 3);
            form.add(catalogRow, 1, 3, 3, 1);
            GridPane.setHgrow(catalogSearch, Priority.ALWAYS);
        }
        GridPane.setHgrow(name, Priority.ALWAYS);
        totals.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        totals.setWrapText(true);
        message.setWrapText(true);
        add.setOnAction(event -> addItem());
        remove.setOnAction(event -> removeItem());
        var footer = new VBox(12, totals, form, new FlowPane(10, 10, add, remove), message);
        footer.setPadding(new Insets(16, 0, 0, 0));
        setBottom(footer);
        reload();
    }

    private void addItem() {
        try {
            String quantityText = quantity.getText().strip();
            if (!quantityText.matches("[0-9]+")) throw new IllegalArgumentException("Количество должно быть целым числом больше нуля.");
            int count;
            try { count = Integer.parseInt(quantityText); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Количество слишком велико."); }
            String priceText = price.getText().strip();
            if (!priceText.matches("[0-9]+([.,][0-9]{1,2})?")) {
                throw new IllegalArgumentException("Введите неотрицательную цену, не более двух знаков после запятой.");
            }
            service.addItem(orderId, type.getValue(), name.getText(), count, new BigDecimal(priceText.replace(',', '.')));
        } catch (RuntimeException e) {
            showError(e);
            return; // При ошибке сохраняем содержимое формы.
        }
        name.clear();
        quantity.setText("1");
        price.clear();
        catalog.setValue(null);
        afterMutation("Позиция добавлена.");
    }

    private void removeItem() {
        OrderItem selected = table.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        try { service.removeItem(orderId, selected.id()); }
        catch (RuntimeException e) { showError(e); return; }
        afterMutation("Позиция удалена.");
    }

    private void afterMutation(String success) {
        try { reload(); message.setText(success); }
        catch (RuntimeException e) {
            lockEditing();
            e.printStackTrace();
            message.setText(success + " Не удалось обновить данные. Нажмите «Обновить карточку».");
        }
    }

    private void reload() {
        var loadedOrder = service.getOrder(orderId);
        var parts = partService == null ? java.util.List.<Part>of() : partService.getParts();
        Part previous = catalog.getValue();
        allParts = List.copyOf(parts);
        order = loadedOrder;
        filterCatalog(previous);
        heading.setText("Заказ №" + orderId + " — " + order.getStatus());
        table.getItems().setAll(order.getItems());
        totals.setText("Работы: " + Money.format(order.calculateServicesTotal())
                + "    Комплектующие: " + Money.format(order.calculatePartsTotal())
                + "    Итого: " + Money.format(order.calculateTotal()));
        form.setDisable(!order.canEditItems());
        add.setDisable(!order.canEditItems());
        updateCatalogControls();
        updateRemoveButton();
    }

    private void filterCatalog(Part previous) {
        if (updatingCatalog) return;
        String query = catalogSearch.getText().strip().toLowerCase(Locale.ROOT);
        var visible = allParts.stream().filter(part -> part.sku().toLowerCase(Locale.ROOT).contains(query)
                || part.name().toLowerCase(Locale.ROOT).contains(query)).toList();
        Part current = previous == null || type.getValue() != ItemType.PART ? null
                : visible.stream().filter(part -> part.id() == previous.id()).findFirst().orElse(null);
        // Замена списка может автоматически изменить индекс ComboBox. Подавляем
        // автозаполнение до восстановления именно выбранного id, а не соседней строки.
        updatingCatalog = true;
        try {
            catalog.getSelectionModel().clearSelection();
            catalog.setValue(null);
            catalog.getItems().setAll(visible);
            catalog.getSelectionModel().clearSelection();
            catalog.setValue(null);
            if (current != null) catalog.getSelectionModel().select(current);
            if (previous != null) {
                name.setText(current == null ? "" : current.name());
                price.setText(current == null ? "" : Money.format(current.unitPrice()));
            }
        } finally { updatingCatalog = false; }
        updateCatalogControls();
    }

    private void updateCatalogControls() {
        boolean enabled = partService != null && order != null && order.canEditItems() && type.getValue() == ItemType.PART;
        catalogSearch.setDisable(!enabled);
        catalog.setDisable(!enabled || catalog.getItems().isEmpty());
        catalog.setPromptText(allParts.isEmpty() ? "Каталог пуст — введите комплектующее вручную"
                : catalog.getItems().isEmpty() ? "Совпадений нет — измените поиск"
                : "Выберите комплектующее (найдено: " + catalog.getItems().size() + ")");
        manual.setDisable(!enabled || catalog.getValue() == null);
        boolean fromCatalog = type.getValue() == ItemType.PART && catalog.getValue() != null;
        name.setEditable(!fromCatalog);
        price.setEditable(!fromCatalog);
    }

    private void updateRemoveButton() {
        remove.setDisable(order == null || !order.canEditItems() || table.getSelectionModel().getSelectedItem() == null);
    }

    private void lockEditing() {
        order = null;
        form.setDisable(true);
        add.setDisable(true);
        remove.setDisable(true);
        updateCatalogControls();
    }

    private void showError(RuntimeException e) {
        if (!(e instanceof IllegalArgumentException || e instanceof IllegalStateException)) e.printStackTrace();
        message.setText(e.getMessage());
    }

    private void column(String title, Function<OrderItem, String> value, double width) {
        var column = new TableColumn<OrderItem, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }
}
