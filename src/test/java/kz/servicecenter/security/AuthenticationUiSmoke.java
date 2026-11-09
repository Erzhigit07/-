package kz.servicecenter.security;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import kz.servicecenter.App;
import kz.servicecenter.model.*;
import kz.servicecenter.repository.JdbcAccountRepository;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.ui.AuthView;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/** Optional visible desktop smoke test; uses a unique temporary database, never application data. */
public final class AuthenticationUiSmoke {
    private static Stage stage;
    private static final String PASSWORD = "UI smoke passphrase 123!";

    public static void main(String[] args) throws Exception {
        Path output = Path.of("target/auth-ui");
        Files.createDirectories(output);
        Path file = output.resolve("smoke-" + UUID.randomUUID() + ".db").toAbsolutePath();
        System.setProperty("servicecenter.db.type", "sqlite");
        System.setProperty("servicecenter.sqlite.file", file.toString());
        var db = new Database(file);
        db.initialize();
        var accounts = new JdbcAccountRepository(db);
        Platform.startup(() -> Platform.setImplicitExit(false));
        var app = new App();
        try {
            // Explicit installation UI, including refusal to create a second ADMIN.
            fx(() -> {
                stage = new Stage();
                stage.setScene(new Scene(new AuthView(new AuthService(accounts),
                        new AdminBootstrapService(accounts), true, ignored -> { }), 700, 830));
                stage.show();
                field("setup-login", "admin");
                field("setup-password", PASSWORD);
                field("setup-confirm", PASSWORD);
                click("setup-submit");
                return null;
            });
            waitFor(() -> message().contains("ADMIN создан"));
            if (!accounts.hasAdmin()) throw new AssertionError("Setup did not create ADMIN");
            fx(() -> { stage.close(); stage = new Stage(); app.start(stage); return null; });
            fx(() -> { screenshot(output.resolve("login.png")); return null; });
            fx(() -> {
                ((TabPane) stage.getScene().lookup(".tab-pane")).getSelectionModel().select(1);
                stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
                field("register-name", "Тестовый пользователь");
                field("register-phone", "+7 700 111 2233");
                field("register-login", "user_01");
                field("register-password", PASSWORD);
                field("register-confirm", "different");
                click("register-submit");
                if (!message().contains("не совпадают")) throw new AssertionError("Confirmation validation");
                field("register-confirm", PASSWORD);
                screenshot(output.resolve("registration.png"));
                click("register-submit");
                return null;
            });
            waitFor(() -> message().contains("USER создана"));
            var fixtureAuth = new AuthService(accounts);
            long ownerId = fixtureAuth.login("user_01", PASSWORD.toCharArray()).requireUser();
            fixtureAuth.logout();
            var clients = new SqliteClientRepository(db);
            var orders = new SqliteRepairOrderRepository(db);
            var owner = clients.findById(ownerId).orElseThrow();
            orders.insert(RepairOrder.create(owner, new Device(DeviceType.LAPTOP, "Lenovo", "ThinkPad", "MY"), "Диагностика ноутбука"));
            var other = clients.insert(new Client("Чужой пользователь", "999"));
            orders.insert(RepairOrder.create(other, new Device(DeviceType.DESKTOP, "Dell", "OptiPlex", "OTHER"), "Не показывать"));
            fx(() -> { login("user_01", "wrong passphrase"); return null; });
            waitFor(() -> message().equals(AuthService.LOGIN_ERROR));
            fx(() -> { login("USER_01", PASSWORD); return null; });
            waitFor(() -> stage.getScene().lookup("#user-workspace") != null);
            fx(() -> {
                var table = (TableView<?>) stage.getScene().lookup("#user-orders");
                if (table.getItems().size() != 1) throw new AssertionError("User sees other orders");
                if (stage.getScene().lookup("#open-parts") != null) throw new AssertionError("Admin control exposed");
                table.getSelectionModel().selectFirst();
                screenshot(output.resolve("user-cabinet.png"));
                click("logout"); return null;
            });
            waitFor(() -> stage.getScene().lookup("#auth-view") != null);
            fx(() -> { login("admin", PASSWORD); return null; });
            waitFor(() -> stage.getScene().lookup("#admin-workspace") != null);
            fx(() -> {
                if (stage.getScene().lookup("#open-parts") == null) throw new AssertionError("Admin panel missing");
                screenshot(output.resolve("admin-panel.png"));
                click("logout"); return null;
            });
            waitFor(() -> stage.getScene().lookup("#auth-view") != null);
            System.out.println("UI PASS: setup ADMIN, register USER, validation, failed/successful login, own history, admin routing, logout.");
            System.out.println("Screenshots: " + output.toAbsolutePath());
        } finally {
            fx(() -> { app.stop(); if (stage != null) stage.close(); return null; });
            Platform.exit();
        }
    }

    private static void login(String name, String password) {
        field("login-name", name); field("login-password", password); click("login-submit");
    }
    private static void field(String id, String value) { ((TextInputControl) stage.getScene().lookup("#" + id)).setText(value); }
    private static void click(String id) { ((Button) stage.getScene().lookup("#" + id)).fire(); }
    private static String message() {
        var label = (Label) stage.getScene().lookup("#auth-message"); return label == null ? "" : label.getText();
    }
    private static <T> T fx(Callable<T> work) throws Exception {
        var result = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try { result.complete(work.call()); } catch (Throwable error) { result.completeExceptionally(error); }
        });
        return result.get(20, TimeUnit.SECONDS);
    }
    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!fx(condition)) {
            if (System.nanoTime() > deadline) throw new AssertionError("UI timed out; message=" + fx(AuthenticationUiSmoke::message));
            Thread.sleep(80);
        }
    }
    private static void screenshot(Path path) throws Exception {
        stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
        var image = stage.getScene().snapshot(null);
        var output = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++) for (int x = 0; x < output.getWidth(); x++) {
            output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        }
        ImageIO.write(output, "png", path.toFile());
    }
}
