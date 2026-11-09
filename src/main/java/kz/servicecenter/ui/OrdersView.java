package kz.servicecenter.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.model.*;
import kz.servicecenter.service.RepairOrderService;
import kz.servicecenter.service.TechnicianService;
import kz.servicecenter.service.ClientService;
import kz.servicecenter.service.PartService;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;
import java.util.function.Supplier;

public final class OrdersView extends BorderPane {
    private final RepairOrderService service;
    private final TechnicianService technicianService;
    private final ClientService clientService;
    private final PartService partService;
    private final Supplier<String> demoDataLoader;
    private final Label demoDataMessage = new Label();
    private final TableView<RepairOrder> table = new TableView<>();
    private final ObservableList<RepairOrder> allOrders = FXCollections.observableArrayList();
    private final FilteredList<RepairOrder> filteredOrders = new FilteredList<>(allOrders);
    private final TextField numberSearch = new TextField();
    private final TextField clientSearch = new TextField();
    private final ComboBox<FilterOption<RepairStatus>> statusFilter = new ComboBox<>();
    private final ComboBox<FilterOption<Long>> technicianFilter = new ComboBox<>();
    private final Label searchFeedback = new Label();
    private final Label resultCount = new Label();
    private boolean updatingFilters;
    private final ComboBox<RepairStatus> nextStatus = new ComboBox<>();
    private final Button changeStatus = new Button("Изменить статус");
    private final TextArea details = new TextArea();
    private final ComboBox<Technician> technician = new ComboBox<>();
    private final Button assignTechnician = new Button("Назначить мастера");
    private final Button orderItems = new Button("Работы и комплектующие");

    public OrdersView(RepairOrderService service, TechnicianService technicianService, ClientService clientService) {
        this(service, technicianService, clientService, null, null);
    }

    public OrdersView(RepairOrderService service, TechnicianService technicianService, ClientService clientService,
                      PartService partService, Supplier<String> demoDataLoader) {
        this.service = service;
        this.technicianService = technicianService;
        this.clientService = clientService;
        this.partService = partService;
        this.demoDataLoader = demoDataLoader;
        setPadding(new Insets(20));
        var title = new Label("Заказы на ремонт");
        title.setStyle("-fx-font-size: 24px; -fx-font-weight: bold;");
        var create = new Button("Новый заказ");
        create.setOnAction(event -> safely(this::showCreateDialog));
        var refresh = new Button("Обновить");
        refresh.setOnAction(event -> safely(this::reload));
        var masters = new Button("Мастера");
        masters.setOnAction(event -> safely(this::showTechniciansDialog));
        var clients = new Button("Клиенты");
        clients.setOnAction(event -> safely(this::showClientsDialog));
        orderItems.setOnAction(event -> safely(this::showOrderItemsDialog));
        var actions = new FlowPane(10, 10, create, clients, masters);
        if (partService != null) {
            var parts = new Button("Комплектующие");
            parts.setId("open-parts");
            parts.setOnAction(event -> safely(this::showPartsDialog));
            actions.getChildren().add(parts);
        }
        actions.getChildren().addAll(orderItems, refresh);
        if (demoDataLoader != null) {
            var demo = new Button("Загрузить демоданные");
            demo.setId("load-demo-data");
            demo.setOnAction(event -> safely(this::loadDemoData));
            actions.getChildren().add(demo);
        }
        demoDataMessage.setId("demo-data-message");
        demoDataMessage.setWrapText(true);
        demoDataMessage.visibleProperty().bind(demoDataMessage.textProperty().isNotEmpty());
        demoDataMessage.managedProperty().bind(demoDataMessage.visibleProperty());
        var header = new VBox(12, title, actions, demoDataMessage, createFilters());
        header.setPadding(new Insets(0, 0, 16, 0));
        setTop(header);

        column("№", order -> Long.toString(order.getId()), 60);
        column("Клиент", order -> order.getClient().name(), 160);
        column("Телефон", order -> order.getClient().phone(), 140);
        column("Устройство", order -> order.getDevice().toString(), 270);
        column("Статус", order -> order.getStatus().toString(), 130);
        column("Мастер", order -> order.getTechnician()
                .map(value -> value.name() + " (№" + value.id() + ")").orElse("Не назначен"), 200);
        column("Итого", order -> Money.format(order.calculateTotal()), 130);
        column("Принят", order -> order.getCreatedAt().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")), 160);
        var sortedOrders = new SortedList<>(filteredOrders);
        sortedOrders.comparatorProperty().bind(table.comparatorProperty());
        table.setItems(sortedOrders);
        table.setPlaceholder(new Label("Заказов пока нет. Нажмите «Новый заказ»."));
        table.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> select(selected));
        setCenter(table);

        details.setEditable(false);
        details.setWrapText(true);
        details.setPrefRowCount(3);
        details.setPromptText("Выберите заказ для просмотра неисправности и смены статуса.");
        nextStatus.setPromptText("Следующий статус");
        changeStatus.setOnAction(event -> safely(() -> {
            RepairOrder selected = table.getSelectionModel().getSelectedItem();
            if (selected == null || nextStatus.getValue() == null) return;
            service.changeStatus(selected.getId(), nextStatus.getValue());
            reload();
        }));
        nextStatus.valueProperty().addListener((observable, previous, selected) -> changeStatus.setDisable(selected == null));
        technician.setPrefWidth(320);
        technician.valueProperty().addListener((observable, previous, selected) -> updateAssignmentButton());
        assignTechnician.setOnAction(event -> safely(() -> {
            RepairOrder order = table.getSelectionModel().getSelectedItem();
            Technician selected = technician.getValue();
            if (order == null || selected == null) return;
            service.assignTechnician(order.getId(), selected.id());
            reload();
        }));
        var footer = new VBox(10, details, new FlowPane(10, 10, nextStatus, changeStatus),
                new FlowPane(10, 10, new Label("Ответственный:"), technician, assignTechnician));
        footer.setPadding(new Insets(16, 0, 0, 0));
        setBottom(footer);
        select(null);
        reload();
    }

    private void column(String title, Function<RepairOrder, String> value, double width) {
        var column = new TableColumn<RepairOrder, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }

    private void select(RepairOrder order) {
        orderItems.setDisable(order == null);
        nextStatus.getItems().setAll(order == null ? java.util.List.of() : order.getStatus().allowedNext());
        nextStatus.setValue(null);
        nextStatus.setDisable(nextStatus.getItems().isEmpty());
        changeStatus.setDisable(true);
        technician.setValue(order == null ? null : order.getTechnician().orElse(null));
        technician.setDisable(order == null || !order.canAssignTechnician() || technician.getItems().isEmpty());
        updateAssignmentButton();
        details.setText(order == null ? "" : "Неисправность: " + order.getProblem()
                + "\nСерийный номер: " + (order.getDevice().serialNumber().isBlank() ? "не указан" : order.getDevice().serialNumber())
                + "\nРаботы: " + Money.format(order.calculateServicesTotal()) + "    Комплектующие: " + Money.format(order.calculatePartsTotal())
                + "    Итого: " + Money.format(order.calculateTotal()));
    }

    private void reload() {
        var selected = table.getSelectionModel().getSelectedItem();
        long id = selected == null ? -1 : selected.getId();
        var orders = service.getOrders();
        var masters = technicianService.getTechnicians();
        Long selectedMaster = technicianFilter.getValue().value();
        updatingFilters = true;
        try {
            // Обновляем и отображаемую ячейку ComboBox, даже если новый объект равен прежнему.
            technicianFilter.setValue(null);
            technicianFilter.getItems().setAll(java.util.List.of(new FilterOption<>("Все мастера", null), new FilterOption<>("Не назначен", 0L)));
            for (Technician master : masters) {
                technicianFilter.getItems().add(new FilterOption<>(master.toString(), master.id()));
            }
            technicianFilter.setValue(technicianFilter.getItems().stream()
                    .filter(option -> java.util.Objects.equals(option.value(), selectedMaster)).findFirst()
                    .orElse(technicianFilter.getItems().getFirst()));
        } finally {
            updatingFilters = false;
        }
        table.getSelectionModel().clearSelection();
        technician.getItems().setAll(masters);
        technician.setPromptText(masters.isEmpty() ? "Добавьте мастера через «Мастера»" : "Выберите мастера");
        allOrders.setAll(orders);
        applyFilters(id);
    }

    private VBox createFilters() {
        numberSearch.setId("order-number-search");
        numberSearch.setPromptText("Точный номер");
        numberSearch.setPrefWidth(130);
        clientSearch.setId("order-client-search");
        clientSearch.setPromptText("Имя или часть имени");
        clientSearch.setPrefWidth(230);
        statusFilter.setId("order-status-filter");
        statusFilter.setPrefWidth(170);
        statusFilter.getItems().add(new FilterOption<>("Все статусы", null));
        for (RepairStatus status : RepairStatus.values()) statusFilter.getItems().add(new FilterOption<>(status.toString(), status));
        statusFilter.setValue(statusFilter.getItems().getFirst());
        technicianFilter.setId("order-technician-filter");
        technicianFilter.setPrefWidth(300);
        technicianFilter.getItems().add(new FilterOption<>("Все мастера", null));
        technicianFilter.setValue(technicianFilter.getItems().getFirst());
        var reset = new Button("Сбросить фильтры");
        reset.setOnAction(event -> {
            updatingFilters = true;
            try {
                numberSearch.clear();
                clientSearch.clear();
                statusFilter.setValue(statusFilter.getItems().getFirst());
                technicianFilter.setValue(technicianFilter.getItems().getFirst());
            } finally { updatingFilters = false; }
            applyFilters();
        });
        numberSearch.textProperty().addListener((observable, previous, value) -> applyFilters());
        clientSearch.textProperty().addListener((observable, previous, value) -> applyFilters());
        statusFilter.valueProperty().addListener((observable, previous, value) -> applyFilters());
        technicianFilter.valueProperty().addListener((observable, previous, value) -> applyFilters());
        searchFeedback.setWrapText(true);
        searchFeedback.setStyle("-fx-text-fill: #b42318;");
        searchFeedback.managedProperty().bind(searchFeedback.visibleProperty());
        searchFeedback.setVisible(false);
        resultCount.setId("order-result-count");
        return new VBox(8, new FlowPane(12, 10,
                new VBox(4, new Label("Номер заказа"), numberSearch),
                new VBox(4, new Label("Клиент"), clientSearch),
                new VBox(4, new Label("Статус"), statusFilter),
                new VBox(4, new Label("Мастер"), technicianFilter)),
                new FlowPane(12, 8, reset, resultCount), searchFeedback);
    }

    private void applyFilters() {
        if (updatingFilters) return;
        var selected = table.getSelectionModel().getSelectedItem();
        applyFilters(selected == null ? -1 : selected.getId());
    }

    private void applyFilters(long selectedId) {
        // Скрытая строка не должна оставаться целью кнопок смены статуса или мастера.
        table.getSelectionModel().clearSelection();
        try {
            var status = statusFilter.getValue();
            var master = technicianFilter.getValue();
            filteredOrders.setPredicate(new OrderFilter(numberSearch.getText(), clientSearch.getText(),
                    status == null ? null : status.value(), master == null ? null : master.value()));
            searchFeedback.setText("");
            searchFeedback.setVisible(false);
            table.setPlaceholder(new Label(allOrders.isEmpty() ? "Заказов пока нет. Нажмите «Новый заказ»."
                    : "Ничего не найдено. Измените условия поиска или сбросьте фильтры."));
        } catch (IllegalArgumentException e) {
            filteredOrders.setPredicate(order -> false);
            searchFeedback.setText(e.getMessage());
            searchFeedback.setVisible(true);
            table.setPlaceholder(new Label("Проверьте номер заказа."));
        }
        resultCount.setText("Показано: " + filteredOrders.size() + " из " + allOrders.size());
        table.getItems().stream().filter(order -> order.getId() == selectedId).findFirst()
                .ifPresent(order -> table.getSelectionModel().select(order));
        select(table.getSelectionModel().getSelectedItem());
    }

    private record FilterOption<T>(String label, T value) {
        @Override public String toString() { return label; }
    }

    private void updateAssignmentButton() {
        RepairOrder order = table.getSelectionModel().getSelectedItem();
        Technician selected = technician.getValue();
        assignTechnician.setDisable(order == null || !order.canAssignTechnician() || selected == null
                || order.getTechnician().map(value -> value.id() == selected.id()).orElse(false));
    }

    private void showClientsDialog() {
        var selected = table.getSelectionModel().getSelectedItem();
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Клиенты и история заказов");
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(new ClientsView(clientService, selected == null ? 0 : selected.getClient().id()));
        dialog.showAndWait();
        reload();
    }

    private void showTechniciansDialog() {
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Справочник мастеров");
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(new TechniciansView(technicianService));
        dialog.showAndWait();
        reload();
    }

    private void showOrderItemsDialog() {
        RepairOrder selected = table.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Работы и комплектующие — заказ №" + selected.getId());
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(new OrderItemsView(service, selected.getId(), partService));
        dialog.showAndWait();
        reload();
    }

    private void showPartsDialog() {
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Справочник комплектующих");
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(new PartsView(partService));
        dialog.showAndWait();
    }

    private void loadDemoData() {
        String result = demoDataLoader.get();
        demoDataMessage.setText(result);
        try { reload(); }
        catch (RuntimeException error) {
            error.printStackTrace();
            demoDataMessage.setText(result + " Список заказов не обновился. Нажмите «Обновить».");
        }
    }

    private void showCreateDialog() {
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Приём устройства");
        var save = new ButtonType("Создать заказ", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        var name = new TextField();
        var phone = new TextField();
        var existingClient = new ComboBox<>(FXCollections.observableArrayList(clientService.getClients()));
        existingClient.setId("existing-client");
        existingClient.setPromptText("Выберите клиента или заполните поля ниже");
        existingClient.setMaxWidth(Double.MAX_VALUE);
        existingClient.valueProperty().addListener((observable, previous, selected) -> {
            name.setText(selected == null ? "" : selected.name());
            phone.setText(selected == null ? "" : selected.phone());
            name.setEditable(selected == null);
            phone.setEditable(selected == null);
        });
        var newClient = new Button("Новый клиент");
        newClient.setOnAction(event -> { existingClient.setValue(null); name.clear(); phone.clear(); name.requestFocus(); });
        var type = new ComboBox<>(FXCollections.observableArrayList(DeviceType.values()));
        type.setValue(DeviceType.LAPTOP);
        var manufacturer = new TextField();
        var model = new TextField();
        var serial = new TextField();
        serial.setPromptText("Необязательно");
        var problem = new TextArea();
        problem.setPrefRowCount(3);
        problem.setWrapText(true);
        var form = new GridPane();
        form.setHgap(12);
        form.setVgap(10);
        form.setPadding(new Insets(16));
        form.addRow(0, new Label("Клиент из справочника"), existingClient);
        form.addRow(1, new Label(""), newClient);
        form.addRow(2, new Label("Имя клиента"), name);
        form.addRow(3, new Label("Телефон"), phone);
        form.addRow(4, new Label(""), new Label("Данные выбранного клиента редактируются в разделе «Клиенты»."));
        form.addRow(5, new Label("Тип устройства"), type);
        form.addRow(6, new Label("Производитель"), manufacturer);
        form.addRow(7, new Label("Модель"), model);
        form.addRow(8, new Label("Серийный номер"), serial);
        form.addRow(9, new Label("Неисправность"), problem);
        dialog.getDialogPane().setContent(form);
        dialog.getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            try {
                Client client = existingClient.getValue() == null ? new Client(name.getText(), phone.getText()) : existingClient.getValue();
                service.createOrder(client,
                        new Device(type.getValue(), manufacturer.getText(), model.getText(), serial.getText()), problem.getText());
            } catch (RuntimeException e) {
                event.consume(); // При ошибке оставляем введённые данные в форме.
                showError(e);
            }
        });
        dialog.showAndWait();
        safely(this::reload);
    }

    private void safely(Runnable action) {
        try { action.run(); } catch (RuntimeException e) { showError(e); }
    }

    private void showError(RuntimeException error) {
        if (!(error instanceof IllegalArgumentException)) error.printStackTrace();
        var alert = new Alert(Alert.AlertType.ERROR, error.getMessage(), ButtonType.OK);
        alert.initOwner(getScene().getWindow());
        alert.setHeaderText("Не удалось выполнить действие");
        alert.showAndWait();
    }
}
