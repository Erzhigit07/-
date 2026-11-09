package kz.servicecenter.security;

/** Trusted identities exist only in the test source set. Production sessions require AuthService.login. */
public final class TestSessions {
    private TestSessions() { }
    public static Session admin() { return new Session(new Account("test-admin", "admin", Role.ADMIN, null)); }
    public static Session user(long clientId) { return new Session(new Account("test-user", "user", Role.USER, clientId)); }
}
