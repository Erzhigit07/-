package kz.servicecenter;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.Priority;
import javafx.geometry.Insets;
import javafx.stage.Stage;
import kz.servicecenter.config.RepositoryFactory;
import kz.servicecenter.config.StorageSettings;
import kz.servicecenter.service.RepairOrderService;
import kz.servicecenter.service.TechnicianService;
import kz.servicecenter.service.ClientService;
import kz.servicecenter.service.PartService;
import kz.servicecenter.ui.OrdersView;
import kz.servicecenter.ui.AuthView;
import kz.servicecenter.ui.UserCabinetView;
import kz.servicecenter.security.*;
import kz.servicecenter.service.UserCabinetService;

public final class App extends Application {
    private AuthService auth;
    private RepositoryFactory.Storage storage;
    private Stage stage;
    private boolean setupMode;

    @Override
    public void start(Stage stage) {
        try {
            this.stage = stage;
            storage = RepositoryFactory.open(StorageSettings.load());
            auth = new AuthService(storage.accounts());
            setupMode = getParameters() != null && getParameters().getRaw().contains("--setup-admin");
            showLogin();
            stage.show();
        } catch (RuntimeException e) {
            new Alert(Alert.AlertType.ERROR, "Не удалось запустить приложение: " + e.getMessage()).showAndWait();
            javafx.application.Platform.exit();
        }
    }

    private void showLogin() {
        auth.logout();
        stage.setTitle("Сервисный центр — вход · " + storage.description());
        stage.setMinWidth(580);
        stage.setMinHeight(600);
        stage.setScene(new Scene(new AuthView(auth, new AdminBootstrapService(storage.accounts()), setupMode, this::showWorkspace), 700, 830));
        stage.sizeToScene();
    }

    private void showWorkspace(Session session) {
        var account = session.account();
        javafx.scene.Node content;
        if (account.role() == Role.ADMIN) {
            session.requireAdmin();
            var service = new RepairOrderService(session, storage.orders(), storage.technicians());
            content = new OrdersView(service, new TechnicianService(session, storage.technicians()),
                    new ClientService(session, storage.clients(), storage.orders()), new PartService(session, storage.parts()),
                    () -> { session.requireAdmin(); return storage.demoLoader().get(); });
        } else {
            content = new UserCabinetView(new UserCabinetService(session, storage.clients(), storage.orders()));
        }
        var logout = new Button("Выйти");
        logout.setId("logout");
        logout.setOnAction(event -> showLogin());
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var bar = new HBox(12, new Label(account.login() + " · " + account.role()), spacer, logout);
        bar.setPadding(new Insets(12, 20, 12, 20));
        bar.setStyle("-fx-background-color: #e8eef7;");
        var root = new BorderPane(content);
        root.setId(account.role() == Role.ADMIN ? "admin-workspace" : "user-workspace");
        root.setTop(bar);
        stage.setTitle("Сервисный центр — " + account.role() + " · " + storage.description());
        stage.setMinWidth(900);
        stage.setMinHeight(600);
        stage.setScene(new Scene(root, 1250, 760));
        stage.sizeToScene();
    }

    @Override public void stop() { if (auth != null) auth.logout(); }

    public static void main(String[] args) { launch(args); }
}
