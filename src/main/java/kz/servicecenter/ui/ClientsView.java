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
import kz.servicecenter.service.ClientService;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class ClientsView extends BorderPane {
    private final ClientService service;
    private final TableView<Client> clients = new TableView<>();
    private final ObservableList<Client> allClients = FXCollections.observableArrayList();
    private final FilteredList<Client> filteredClients = new FilteredList<>(allClients);
    private final TextField search = new TextField();
    private final Label resultCount = new Label();
    private boolean updatingClients;
    private final TableView<RepairOrder> history = new TableView<>();
    private final TextField name = new TextField();
    private final TextField phone = new TextField();
    private final Label formTitle = new Label();
    private final Label historyTitle = new Label("История заказов");
    private final Label message = new Label();
    private final TextArea orderDetails = new TextArea();
    private final Button save = new Button("Добавить клиента");
    private final Button create = new Button("Новый клиент");
    private Client editing;

    public ClientsView(ClientService service, long selectedClientId) {
        this.service = service;
        setPadding(new Insets(16));
        setPrefSize(1100, 620);
        var title = new Label("Клиенты");
        title.setStyle("-fx-font-size: 24px; -fx-font-weight: bold;");
        create.setOnAction(event -> {
            clients.getSelectionModel().clearSelection();
            selectClient(null);
            message.setText("");
            name.requestFocus();
        });
        var refresh = new Button("Обновить клиентов");
        refresh.setOnAction(event -> {
            try { message.setText(""); reload(editing == null ? 0 : editing.id()); }
            catch (RuntimeException e) { showError(e); }
        });
        var top = new VBox(10, title, new HBox(10, create, refresh));
        top.setPadding(new Insets(0, 0, 12, 0));
        setTop(top);

        clients.setId("clients-table");
        var sortedClients = new SortedList<>(filteredClients);
        sortedClients.comparatorProperty().bind(clients.comparatorProperty());
        clients.setItems(sortedClients);
        column(clients, "№", client -> Long.toString(client.id()), 50);
        column(clients, "Имя", Client::name, 160);
        column(clients, "Телефон", Client::phone, 160);
        clients.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        clients.setPlaceholder(new Label("Клиентов пока нет."));
        clients.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> {
            if (updatingClients) return;
            message.setText("");
            selectClient(selected);
        });
        search.setId("client-search");
        search.setPromptText("Имя или телефон");
        search.setAccessibleText("Имя или телефон");
        search.textProperty().addListener((observable, previous, value) -> applySearch());
        var clearSearch = new Button("Очистить поиск");
        clearSearch.setId("client-search-clear");
        clearSearch.disableProperty().bind(search.textProperty().isEmpty().or(search.disabledProperty()));
        clearSearch.setOnAction(event -> {
            search.clear();
            search.requestFocus();
        });
        HBox.setHgrow(search, Priority.ALWAYS);
        resultCount.setId("client-result-count");
        name.setId("client-name");
        phone.setId("client-phone");
        var form = new GridPane();
        form.setHgap(12);
        form.setVgap(10);
        form.addRow(0, new Label("Имя"), name);
        form.addRow(1, new Label("Телефон"), phone);
        GridPane.setHgrow(name, Priority.ALWAYS);
        GridPane.setHgrow(phone, Priority.ALWAYS);
        save.setOnAction(event -> saveClient());
        var left = new VBox(10, new HBox(8, search, clearSearch), resultCount, clients, formTitle, form, save);
        left.setPadding(new Insets(0, 12, 0, 0));
        left.setMinWidth(320);
        VBox.setVgrow(clients, Priority.ALWAYS);

        history.setId("client-history-table");
        column(history, "Заказ №", order -> Long.toString(order.getId()), 75);
        column(history, "Принят", order -> order.getCreatedAt().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")), 145);
        column(history, "Статус", order -> order.getStatus().toString(), 120);
        column(history, "Итого", order -> Money.format(order.calculateTotal()), 110);
        column(history, "Устройство", order -> order.getDevice().toString(), 210);
        column(history, "Мастер", order -> order.getTechnician().map(Technician::toString).orElse("Не назначен"), 180);
        history.getSelectionModel().selectedItemProperty().addListener((observable, previous, selected) -> showOrder(selected));
        orderDetails.setEditable(false);
        orderDetails.setWrapText(true);
        orderDetails.setPrefRowCount(6);
        orderDetails.setMinHeight(150);
        orderDetails.setPromptText("Выберите заказ, чтобы посмотреть неисправность, работы и комплектующие.");
        historyTitle.setWrapText(true);
        var right = new VBox(10, historyTitle, history, orderDetails);
        right.setPadding(new Insets(0, 0, 0, 12));
        right.setMinWidth(420);
        VBox.setVgrow(history, Priority.ALWAYS);
        var split = new SplitPane(left, right);
        split.setDividerPositions(0.36);
        setCenter(split);
        message.setWrapText(true);
        message.setPadding(new Insets(12, 0, 0, 0));
        setBottom(message);
        selectClient(null);
        reload(selectedClientId);
    }

    private void selectClient(Client client) {
        editing = client;
        name.setText(client == null ? "" : client.name());
        phone.setText(client == null ? "" : client.phone());
        formTitle.setText(client == null ? "Новый клиент — оба поля обязательны" : "Данные клиента №" + client.id());
        save.setText(client == null ? "Добавить клиента" : "Сохранить изменения");
        history.getItems().clear();
        history.getSelectionModel().clearSelection();
        showOrder(null);
        historyTitle.setText(client == null ? "История заказов" : "История: " + client.name() + " (№" + client.id() + ")");
        history.setPlaceholder(new Label(client == null ? "Выберите клиента слева." : "У клиента пока нет заказов."));
        if (client != null) {
            try {
                var orders = service.getHistory(client.id());
                history.getItems().setAll(orders);
                historyTitle.setText("История: " + client.name() + " (№" + client.id() + ") — заказов: " + orders.size());
            } catch (RuntimeException e) {
                history.setPlaceholder(new Label("Не удалось загрузить историю. Обновите клиентов."));
                showError(e);
            }
        }
    }

    private void saveClient() {
        Client saved;
        try {
            saved = editing == null ? service.addClient(name.getText(), phone.getText())
                    : service.updateClient(editing, name.getText(), phone.getText());
        } catch (RuntimeException e) { showError(e); return; }
        // После успешного INSERT форма больше не должна случайно создать вторую запись.
        editing = saved;
        try {
            message.setText("");
            reload(saved.id(), true);
            if (message.getText().isEmpty()) message.setText("Данные клиента сохранены.");
        } catch (RuntimeException e) {
            clients.setDisable(true);
            search.setDisable(true);
            create.setDisable(true);
            save.setDisable(true);
            e.printStackTrace();
            message.setText("Клиент сохранён, но список не обновился. Нажмите «Обновить клиентов».");
        }
    }

    private void reload(long selectedId) {
        reload(selectedId, false);
    }

    private void reload(long selectedId, boolean revealSaved) {
        var list = service.getClients();
        updatingClients = true;
        try {
            clients.getSelectionModel().clearSelection();
            if (revealSaved && list.stream().anyMatch(client -> client.id() == selectedId && !searchPredicate().test(client))) {
                search.clear();
            }
            filteredClients.setPredicate(searchPredicate());
            allClients.setAll(list);
            clients.getItems().stream().filter(client -> client.id() == selectedId).findFirst()
                    .ifPresent(client -> clients.getSelectionModel().select(client));
        } finally { updatingClients = false; }
        clients.setDisable(false);
        search.setDisable(false);
        create.setDisable(false);
        save.setDisable(false);
        updateSearchSummary();
        selectClient(clients.getSelectionModel().getSelectedItem());
        if (revealSaved && clients.getSelectionModel().getSelectedItem() != null) {
            clients.scrollTo(clients.getSelectionModel().getSelectedItem());
        }
    }

    private Predicate<Client> searchPredicate() {
        String query = search.getText().strip();
        String nameQuery = query.toLowerCase(Locale.ROOT);
        return client -> client.name().toLowerCase(Locale.ROOT).contains(nameQuery) || client.phone().contains(query);
    }

    private void applySearch() {
        if (updatingClients) return;
        Client selected = clients.getSelectionModel().getSelectedItem();
        // JavaFX может сбросить выделение при фильтрации. Не перезаполняем форму
        // и не загружаем историю заново, если выбранный клиент остаётся видимым.
        updatingClients = true;
        try {
            clients.getSelectionModel().clearSelection();
            filteredClients.setPredicate(searchPredicate());
            if (selected != null) {
                clients.getItems().stream().filter(client -> client.id() == selected.id()).findFirst()
                        .ifPresent(client -> clients.getSelectionModel().select(client));
            }
        } finally { updatingClients = false; }
        if (selected != null && clients.getSelectionModel().getSelectedItem() == null) {
            selectClient(null);
            message.setText("");
        }
        updateSearchSummary();
    }

    private void updateSearchSummary() {
        resultCount.setText("Показано: " + filteredClients.size() + " из " + allClients.size());
        clients.setPlaceholder(new Label(allClients.isEmpty() ? "Клиентов пока нет. Нажмите «Новый клиент»."
                : "Клиенты не найдены. Измените или очистите поиск."));
    }

    private void showOrder(RepairOrder order) {
        if (order == null) { orderDetails.clear(); return; }
        String items = order.getItems().stream().map(item -> item.type() + ": " + item.name() + " — " + item.quantity()
                + " × " + Money.format(item.unitPrice()) + " = " + Money.format(item.calculateTotal())).collect(Collectors.joining("\n"));
        orderDetails.setText("Заказ №" + order.getId() + ". Неисправность: " + order.getProblem()
                + "\nСерийный номер: " + (order.getDevice().serialNumber().isBlank() ? "не указан" : order.getDevice().serialNumber())
                + "\n" + (items.isEmpty() ? "Работы и комплектующие не добавлены." : items)
                + "\nРаботы: " + Money.format(order.calculateServicesTotal()) + "    Комплектующие: " + Money.format(order.calculatePartsTotal())
                + "    Итого: " + Money.format(order.calculateTotal()));
    }

    private void showError(RuntimeException e) {
        if (!(e instanceof IllegalArgumentException || e instanceof IllegalStateException)) e.printStackTrace();
        message.setText(e.getMessage());
    }

    private static <T> void column(TableView<T> table, String title, Function<T, String> value, double width) {
        var column = new TableColumn<T, String>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        table.getColumns().add(column);
    }
}
