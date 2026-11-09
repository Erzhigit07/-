package kz.servicecenter.security;

import kz.servicecenter.repository.AccountRepository;

/** Used only in the explicitly selected --setup-admin installation mode. */
public final class AdminBootstrapService {
    private final AccountRepository accounts;
    public AdminBootstrapService(AccountRepository accounts) { this.accounts = java.util.Objects.requireNonNull(accounts); }
    public boolean isAvailable() { return !accounts.hasAdmin(); }
    public void create(String login, char[] password) {
        accounts.createFirstAdmin(AuthService.normalizeLogin(login), new PasswordHasher().hash(password));
    }
}
