package kz.servicecenter.security;

import kz.servicecenter.model.Client;
import kz.servicecenter.repository.AccountRepository;
import java.time.Clock;
import java.util.Locale;
import java.util.Objects;

public final class AuthService {
    public static final String LOGIN_ERROR = "Не удалось войти. Проверьте логин и пароль; после 5 ошибок подождите 30 секунд.";
    private final AccountRepository accounts;
    private final PasswordHasher passwords = new PasswordHasher();
    private final Clock clock;
    private final String dummyHash = passwords.hash("unused dummy passphrase!".toCharArray());
    private Session current;

    public AuthService(AccountRepository accounts) { this(accounts, Clock.systemUTC()); }
    public AuthService(AccountRepository accounts, Clock clock) {
        this.accounts = Objects.requireNonNull(accounts);
        this.clock = Objects.requireNonNull(clock);
    }

    public void register(String login, char[] password, String name, String phone) {
        String normalized = normalizeLogin(login);
        var client = new Client(name, phone);
        if (client.name().length() > 450 || client.phone().length() > 256) {
            throw new IllegalArgumentException("Слишком длинное имя или телефон.");
        }
        accounts.registerUser(normalized, passwords.hash(password), client);
    }

    public synchronized Session login(String login, char[] password) {
        logout();
        String normalized;
        try { normalized = normalizeLogin(login); }
        catch (IllegalArgumentException error) { throw new IllegalArgumentException(LOGIN_ERROR); }
        if (password == null || password.length == 0 || password.length > 128) throw new IllegalArgumentException(LOGIN_ERROR);
        var account = accounts.attemptLogin(normalized,
                hash -> passwords.verify(password, hash == null ? dummyHash : hash), clock.millis());
        current = new Session(account.orElseThrow(() -> new IllegalArgumentException(LOGIN_ERROR)));
        return current;
    }

    public synchronized void logout() {
        if (current != null) current.revoke();
        current = null;
    }

    public static String normalizeLogin(String login) {
        String value = login == null ? "" : login.strip().toLowerCase(Locale.ROOT);
        if (!value.matches("[a-z0-9][a-z0-9._-]{2,63}")) {
            throw new IllegalArgumentException("Логин: 3–64 символа, латинские буквы, цифры, точка, дефис или подчёркивание.");
        }
        return value;
    }
}
