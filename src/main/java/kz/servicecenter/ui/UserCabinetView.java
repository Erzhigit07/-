package kz.servicecenter.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.model.Money;
import kz.servicecenter.model.RepairOrder;
import kz.servicecenter.service.UserCabinetService;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

public final class UserCabinetView extends BorderPane {
    private final UserCabinetService service;
    private final TableView<RepairOrder> orders = new TableView<>();
    private final Label profile = new Label();
    private final Label message = new Label();
    private final TextArea details = new TextArea();

    public UserCabinetView(UserCabinetService service) {
        this.service = service;
        setId("user-cabinet");
        setPadding(new Insets(24));
        var title = new Label("Личный кабинет");
        title.setStyle("-fx-font-size: 26px; -fx-font-weight: bold;");
        profile.setId("user-profile");
        var refresh = new Button("Обновить мои заказы");
        refresh.setId("user-refresh");
        refresh.setOnAction(event -> reload());
        message.setWrapText(true);
        var header = new VBox(12, title, profile, refresh, message);
        header.setPadding(new Insets(0, 0, 16, 0));
        setTop(header);
        orders.setId("user-orders");
        orders.setPlaceholder(new Label("У вас пока нет заказов."));
        column("№", order -> Long.toString(order.getId()), 60);
        column("Устройство", order -> order.getDevice().toString(), 250);
        column("Статус", order -> order.getStatus().toString(), 150);
        column("Стоимость", order -> Money.format(order.calculateTotal()), 150);
        column("Дата", order -> order.getCreatedAt().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")), 160);
        details.setEditable(false);
        details.setWrapText(true);
        details.setPrefRowCount(6);
        details.setId("user-order-details");
        orders.getSelectionModel().selectedItemProperty().addListener((observable, old, selected) -> {
            details.clear();
            if (selected != null) {
                try {
                    var order = service.getMyOrder(selected.getId());
                    var text = new StringBuilder(order.getProblem()).append("\n\n");
                    for (var item : order.getItems()) {
                        text.append(item.name()).append(" × ").append(item.quantity()).append(" — ")
                                .append(Money.format(item.calculateTotal())).append('\n');
                    }
                    text.append("\nИтого: ").append(Money.format(order.calculateTotal()));
                    details.setText(text.toString());
                } catch (RuntimeException error) { message.setText(error.getMessage()); }
            }
        });
        setCenter(orders);
        var footer = new VBox(8, new Label("Подробности выбранного заказа"), details);
        footer.setPadding(new Insets(16, 0, 0, 0));
        setBottom(footer);
        reload();
    }

    private void reload() {
        try {
            var client = service.getProfile();
            profile.setText(client.name() + " · " + client.phone());
            orders.getSelectionModel().clearSelection();
            details.clear();
            orders.getItems().setAll(service.getMyOrders());
            message.setText("Мои заказы: " + orders.getItems().size());
        } catch (RuntimeException error) {
            orders.getItems().clear(); details.clear(); profile.setText("");
            message.setText(error.getMessage());
        }
    }

    private void column(String name, Function<RepairOrder, String> value, double width) {
        var column = new TableColumn<RepairOrder, String>(name);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        column.setPrefWidth(width);
        orders.getColumns().add(column);
    }
}
