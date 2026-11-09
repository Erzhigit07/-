package kz.servicecenter.security;

/** Each successful login creates a new session; logout permanently revokes the old one. */
public final class Session {
    private final Account account;
    private volatile boolean active = true;

    Session(Account account) { this.account = java.util.Objects.requireNonNull(account); }

    public Account account() {
        if (!active) throw new SecurityException("Сеанс завершён. Войдите снова.");
        return account;
    }

    public void requireAdmin() {
        if (account().role() != Role.ADMIN) throw new SecurityException("Доступ разрешён только администратору.");
    }

    public long requireUser() {
        if (account().role() != Role.USER) throw new SecurityException("Требуется учётная запись USER.");
        return account.clientId();
    }

    void revoke() { active = false; }
}
