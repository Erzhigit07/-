package kz.servicecenter.security;

import java.util.Objects;

/** Safe session identity: never contains a password or its hash. */
public record Account(String id, String login, Role role, Long clientId) {
    public Account {
        Objects.requireNonNull(id);
        Objects.requireNonNull(login);
        Objects.requireNonNull(role);
        if ((role == Role.USER && (clientId == null || clientId <= 0))
                || (role == Role.ADMIN && clientId != null)) {
            throw new IllegalArgumentException("Некорректная связь учётной записи с клиентом.");
        }
    }
}
