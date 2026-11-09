package kz.servicecenter.ui;

import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import kz.servicecenter.security.AdminBootstrapService;
import kz.servicecenter.security.AuthService;
import kz.servicecenter.security.Session;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public final class AuthView extends BorderPane {
    private final AuthService auth;
    private final Consumer<Session> onLogin;
    private final Label message = new Label();

    public AuthView(AuthService auth, AdminBootstrapService setup, boolean setupMode, Consumer<Session> onLogin) {
        this.auth = auth;
        this.onLogin = onLogin;
        setId("auth-view");
        setPadding(new Insets(28));
        setStyle("-fx-background-color: #f2f5fa; -fx-base: #eef2f8; -fx-background: white; "
                + "-fx-control-inner-background: white; -fx-text-base-color: #21354c; "
                + "-fx-text-background-color: #21354c; -fx-font-family: 'Segoe UI'; -fx-font-size: 14px;");
        var title = new Label("Сервисный центр");
        title.setStyle("-fx-font-size: 28px; -fx-font-weight: bold; -fx-text-fill: #15304c;");
        var subtitle = new Label("Войдите в свою учётную запись");
        subtitle.setStyle("-fx-font-size: 15px; -fx-text-fill: #53657a;");
        message.setId("auth-message");
        message.setWrapText(true);
        message.setMinHeight(42);
        message.setStyle("-fx-text-fill: #314c6b;");
        var tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        var login = new Tab("Вход", loginForm());
        var registration = new Tab("Регистрация", registrationForm(tabs, login));
        tabs.getTabs().addAll(login, registration);
        if (setupMode && setup.isAvailable()) {
            subtitle.setText("Первоначальная настройка администратора");
            var bootstrap = new Tab("Создать ADMIN", setupForm(setup, tabs, login));
            tabs.getTabs().setAll(bootstrap, login);
        } else if (setupMode) {
            message.setText("Администратор уже создан. Войдите с его логином и паролем.");
        }
        var card = new VBox(12, title, subtitle, tabs, message);
        card.setMaxWidth(500);
        card.setPadding(new Insets(26));
        card.setStyle("-fx-background-color: white; -fx-background-radius: 14; -fx-border-color: #dce3ee; -fx-border-radius: 14;");
        var scroll = new ScrollPane(card);
        scroll.setFitToWidth(true);
        scroll.setMaxWidth(540);
        scroll.setPrefWidth(540);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        var center = new HBox(scroll);
        center.setAlignment(Pos.CENTER);
        setCenter(center);
    }

    private VBox loginForm() {
        var login = field("login-name", "Логин");
        var password = password("login-password");
        var submit = new Button("Войти");
        submit.setId("login-submit");
        submit.setMaxWidth(Double.MAX_VALUE);
        Runnable signIn = () -> {
            if (isDisabled()) return;
            String name = login.getText();
            char[] secret = password.getText().toCharArray();
            password.clear();
            background(() -> {
                try { return auth.login(name, secret); }
                finally { Arrays.fill(secret, '\0'); }
            }, onLogin);
        };
        submit.setOnAction(event -> signIn.run());
        password.setOnAction(event -> signIn.run());
        return form(new Label("Логин"), login, new Label("Пароль"), password, submit);
    }

    private VBox registrationForm(TabPane tabs, Tab loginTab) {
        var name = field("register-name", "Ваше имя");
        var phone = field("register-phone", "Телефон");
        var login = field("register-login", "Например, user_01");
        var password = password("register-password");
        var confirm = password("register-confirm");
        var hint = new Label("Создаётся учётная запись USER.\nЛогин: 3–64 латинских символа; пароль: 15–128 символов.");
        hint.setWrapText(true);
        var submit = new Button("Зарегистрироваться");
        submit.setId("register-submit");
        submit.setMaxWidth(Double.MAX_VALUE);
        submit.setOnAction(event -> {
            if (!password.getText().equals(confirm.getText())) { message.setText("Пароли не совпадают."); return; }
            String userLogin = login.getText(), userName = name.getText(), userPhone = phone.getText();
            char[] secret = password.getText().toCharArray();
            password.clear(); confirm.clear();
            background(() -> {
                try { auth.register(userLogin, secret, userName, userPhone); return true; }
                finally { Arrays.fill(secret, '\0'); }
            }, ignored -> {
                name.clear(); phone.clear(); login.clear();
                tabs.getSelectionModel().select(loginTab);
                message.setText("Учётная запись USER создана. Теперь войдите со своим логином и паролем.");
            });
        });
        return form(hint, new Label("Имя"), name, new Label("Телефон"), phone, new Label("Логин"), login,
                new Label("Пароль"), password, new Label("Повторите пароль"), confirm, submit);
    }

    private VBox setupForm(AdminBootstrapService setup, TabPane tabs, Tab loginTab) {
        var hint = new Label("Вы запустили режим настройки владельца проекта. Создайте первого администратора. "
                + "Повторное создание через этот режим будет закрыто.");
        hint.setWrapText(true);
        var login = field("setup-login", "Логин администратора");
        var password = password("setup-password");
        var confirm = password("setup-confirm");
        var submit = new Button("Создать администратора");
        submit.setId("setup-submit");
        submit.setOnAction(event -> {
            if (!password.getText().equals(confirm.getText())) { message.setText("Пароли не совпадают."); return; }
            String userLogin = login.getText();
            char[] secret = password.getText().toCharArray();
            password.clear(); confirm.clear();
            background(() -> {
                try { setup.create(userLogin, secret); return true; }
                finally { Arrays.fill(secret, '\0'); }
            }, ignored -> {
                tabs.getTabs().setAll(loginTab);
                message.setText("ADMIN создан. Войдите со своим логином и паролем.");
            });
        });
        return form(hint, new Label("Логин"), login, new Label("Пароль (15–128 символов)"), password,
                new Label("Повторите пароль"), confirm, submit);
    }

    private <T> void background(Callable<T> work, Consumer<T> onSuccess) {
        setDisable(true);
        message.setText("Подождите…");
        var task = new Task<T>() { @Override protected T call() throws Exception { return work.call(); } };
        task.setOnSucceeded(event -> {
            setDisable(false);
            message.setText("");
            try { onSuccess.accept(task.getValue()); }
            catch (RuntimeException error) { auth.logout(); message.setText("Не удалось открыть кабинет. Повторите вход."); }
        });
        task.setOnFailed(event -> {
            setDisable(false);
            Throwable error = task.getException();
            message.setText(error instanceof IllegalArgumentException || error instanceof IllegalStateException
                    || error instanceof kz.servicecenter.repository.StorageException
                    ? error.getMessage() : "Не удалось выполнить операцию. Повторите попытку.");
        });
        var worker = new Thread(task, "authentication");
        worker.setDaemon(true);
        worker.start();
    }

    private static TextField field(String id, String prompt) {
        var field = new TextField(); field.setId(id); field.setPromptText(prompt); return field;
    }
    private static PasswordField password(String id) { var field = new PasswordField(); field.setId(id); return field; }
    private static VBox form(javafx.scene.Node... nodes) {
        for (var node : nodes) {
            if (node instanceof Label label) label.setStyle("-fx-text-fill: #21354c;");
        }
        var box = new VBox(8, nodes); box.setPadding(new Insets(18, 0, 4, 0)); return box;
    }
}
