package kz.servicecenter.repository;

import kz.servicecenter.model.Client;
import kz.servicecenter.security.Account;
import java.util.Optional;
import java.util.function.Predicate;

public interface AccountRepository {
    /** Creates both rows atomically. Never claims an existing client by name or phone. */
    void registerUser(String login, String passwordHash, Client newClient);
    /** Local installation operation; never called by public registration. */
    void createFirstAdmin(String login, String passwordHash);
    boolean hasAdmin();
    /** Serializes password verification and the persisted attempt counter. Null hash = unknown login. */
    Optional<Account> attemptLogin(String login, Predicate<String> passwordMatches, long nowMillis);
}
