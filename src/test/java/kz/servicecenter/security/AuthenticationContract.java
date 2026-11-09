package kz.servicecenter.security;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

/** The same authentication/authorization contract is exercised against both real SQL dialects. */
public interface AuthenticationContract {
    String PASSWORD = "Мой надёжный пароль 123!";
    AccountRepository accounts();
    ClientRepository clientRepository();
    RepairOrderRepository orderRepository();
    TechnicianRepository technicianRepository();
    PartRepository partRepository();
    Connection authConnection() throws Exception;
    default AuthService auth() { return new AuthService(accounts()); }
    default char[] password() { return PASSWORD.toCharArray(); }

    default long count(String table) throws Exception {
        if (!List.of("user_accounts", "clients").contains(table)) throw new IllegalArgumentException();
        try (var connection = authConnection(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT COUNT(*) FROM " + table)) { rows.next(); return rows.getLong(1); }
    }

    @Test default void registrationCreatesUserWithNewProfileAndPersistsHash() throws Exception {
        var auth = auth();
        auth.register("  UsEr_01  ", password(), "Алия", "+7 700 000 0000");
        var session = auth().login("USER_01", password());
        assertEquals(Role.USER, session.account().role());
        assertEquals("user_01", session.account().login());
        assertEquals("Алия", clientRepository().findById(session.requireUser()).orElseThrow().name());
        assertFalse(accounts().hasAdmin());
        try (var connection = authConnection(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT password_hash FROM user_accounts")) {
            assertTrue(rows.next());
            String hash = rows.getString(1);
            assertFalse(hash.contains(PASSWORD));
            assertTrue(new PasswordHasher().verify(password(), hash));
            assertFalse(session.account().toString().contains(hash));
        }
    }

    @Test default void duplicateLoginIsCaseInsensitiveAndDoesNotLeaveAnOrphanProfile() throws Exception {
        var auth = auth();
        auth.register("user_01", password(), "Первый", "100");
        assertThrows(IllegalArgumentException.class, () -> auth.register(" UsEr_01 ", password(), "Другой", "200"));
        assertEquals(1, count("clients"));
        assertEquals(1, count("user_accounts"));
        assertEquals("Первый", clientRepository().findAll().getFirst().name());
    }

    @Test default void registrationCannotClaimExistingContactsOrTheirHistory() throws Exception {
        var existing = clientRepository().insert(new Client("Ранее созданный", "123"));
        assertThrows(IllegalArgumentException.class, () -> auth().register("impostor", password(), existing.name(), existing.phone()));
        assertEquals(0, count("user_accounts"));
        assertEquals(List.of(existing), clientRepository().findAll());
    }

    @Test default void wrongAndUnknownLoginsHaveTheSameErrorAndFailedLoginRevokesSession() {
        var auth = auth();
        auth.register("user_01", password(), "User", "1");
        var previous = auth.login("user_01", password());
        var wrong = assertThrows(IllegalArgumentException.class, () -> auth.login("user_01", "wrong passphrase".toCharArray()));
        var unknown = assertThrows(IllegalArgumentException.class, () -> auth.login("unknown", password()));
        assertEquals(wrong.getMessage(), unknown.getMessage());
        assertThrows(SecurityException.class, previous::account);
        assertDoesNotThrow(() -> auth.login("user_01", password()));
    }

    @Test default void fifthFailureLocksPersistentlyAndExpiryAllowsLogin() {
        Instant now = Instant.parse("2026-10-20T10:00:00Z");
        var auth = new AuthService(accounts(), Clock.fixed(now, ZoneOffset.UTC));
        auth.register("user_01", password(), "User", "1");
        for (int i = 0; i < 5; i++) {
            assertThrows(IllegalArgumentException.class, () -> auth.login("user_01", "wrong password value".toCharArray()));
        }
        var reopened = new AuthService(accounts(), Clock.fixed(now.plusSeconds(29), ZoneOffset.UTC));
        assertThrows(IllegalArgumentException.class, () -> reopened.login("user_01", password()));
        var expired = new AuthService(accounts(), Clock.fixed(now.plusSeconds(31), ZoneOffset.UTC));
        assertEquals(Role.USER, expired.login("user_01", password()).account().role());
    }

    @Test default void firstAdminIsExplicitAndCannotBeCreatedAgain() throws Exception {
        var setup = new AdminBootstrapService(accounts());
        assertTrue(setup.isAvailable());
        setup.create("admin", password());
        assertFalse(setup.isAvailable());
        assertThrows(IllegalStateException.class, () -> setup.create("admin2", password()));
        assertEquals(1, count("user_accounts"));
        assertEquals(0, count("clients"));
        assertEquals(Role.ADMIN, auth().login("ADMIN", password()).account().role());
    }

    @Test default void concurrentBootstrapCreatesOnlyOneAdministrator() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var work = List.<java.util.concurrent.Callable<Boolean>>of(
                    () -> bootstrapAttempt("admin_a"), () -> bootstrapAttempt("admin_b"));
            int succeeded = 0;
            for (var future : executor.invokeAll(work)) if (future.get()) succeeded++;
            assertEquals(1, succeeded);
            assertEquals(1, count("user_accounts"));
        }
    }

    default boolean bootstrapAttempt(String login) {
        try { new AdminBootstrapService(accounts()).create(login, password()); return true; }
        catch (IllegalStateException expected) { return false; }
    }

    @Test default void invalidInputCreatesNeitherAccountNorProfile() throws Exception {
        var auth = auth();
        assertThrows(IllegalArgumentException.class, () -> auth.register("ab", password(), "Name", "1"));
        assertThrows(IllegalArgumentException.class, () -> auth.register("'; DROP TABLE clients;--", password(), "Name", "1"));
        assertThrows(IllegalArgumentException.class, () -> auth.register("user_01", "short".toCharArray(), "Name", "1"));
        assertThrows(IllegalArgumentException.class, () -> auth.register("user_01", password(), " ", "1"));
        assertThrows(IllegalArgumentException.class, () -> auth.register("user_01", password(), "Name", " "));
        assertEquals(0, count("user_accounts"));
        assertEquals(0, count("clients"));
    }

    @Test default void userCannotInvokeAnyAdministrativeOperationAndOwnHistoryIsIsolated() {
        var auth = auth();
        auth.register("user_01", password(), "First", "1");
        var session = auth.login("user_01", password());
        long clientId = session.requireUser();
        var owner = clientRepository().findById(clientId).orElseThrow();
        var other = clientRepository().insert(new Client("Other", "2"));
        var ownOrder = orderRepository().insert(RepairOrder.create(owner, new Device(DeviceType.LAPTOP, "Brand", "Model", "1"), "My problem"));
        var otherOrder = orderRepository().insert(RepairOrder.create(other, new Device(DeviceType.LAPTOP, "Other", "Model", "2"), "Private"));
        var cabinet = new UserCabinetService(session, clientRepository(), orderRepository());
        assertEquals(owner, cabinet.getProfile());
        assertEquals(List.of(ownOrder.getId()), cabinet.getMyOrders().stream().map(RepairOrder::getId).toList());
        assertEquals(ownOrder.getId(), cabinet.getMyOrder(ownOrder.getId()).getId());
        assertEquals(assertThrows(IllegalArgumentException.class, () -> cabinet.getMyOrder(-1)).getMessage(),
                assertThrows(IllegalArgumentException.class, () -> cabinet.getMyOrder(otherOrder.getId())).getMessage());
        var clients = new ClientService(session, clientRepository(), orderRepository());
        var parts = new PartService(session, partRepository());
        var masters = new TechnicianService(session, technicianRepository());
        var orders = new RepairOrderService(session, orderRepository(), technicianRepository());
        assertAll(
                () -> assertThrows(SecurityException.class, clients::getClients),
                () -> assertThrows(SecurityException.class, () -> clients.addClient("X", "1")),
                () -> assertThrows(SecurityException.class, () -> clients.updateClient(owner, "X", "1")),
                () -> assertThrows(SecurityException.class, () -> clients.getHistory(clientId)),
                () -> assertThrows(SecurityException.class, parts::getParts),
                () -> assertThrows(SecurityException.class, () -> parts.addPart("X", "Name", BigDecimal.ONE)),
                () -> assertThrows(SecurityException.class, () -> parts.updatePart(null, "X", "Name", BigDecimal.ONE)),
                () -> assertThrows(SecurityException.class, masters::getTechnicians),
                () -> assertThrows(SecurityException.class, () -> masters.addTechnician("X", "1", "PC")),
                () -> assertThrows(SecurityException.class, () -> masters.updateTechnician(null, "X", "1", "PC")),
                () -> assertThrows(SecurityException.class, orders::getOrders),
                () -> assertThrows(SecurityException.class, () -> orders.getOrder(ownOrder.getId())),
                () -> assertThrows(SecurityException.class, () -> orders.createOrder(owner, ownOrder.getDevice(), "X")),
                () -> assertThrows(SecurityException.class, () -> orders.changeStatus(ownOrder.getId(), RepairStatus.CANCELLED)),
                () -> assertThrows(SecurityException.class, () -> orders.assignTechnician(ownOrder.getId(), 1)),
                () -> assertThrows(SecurityException.class, () -> orders.addItem(ownOrder.getId(), ItemType.PART, "X", 1, BigDecimal.ONE)),
                () -> assertThrows(SecurityException.class, () -> orders.removeItem(ownOrder.getId(), 1)));
        auth.logout();
        assertThrows(SecurityException.class, cabinet::getProfile);
        assertThrows(SecurityException.class, cabinet::getMyOrders);
        assertThrows(SecurityException.class, () -> cabinet.getMyOrder(ownOrder.getId()));
    }

    @Test default void logoutPermanentlyRevokesOldAdminServicesEvenAfterNextLogin() {
        new AdminBootstrapService(accounts()).create("admin", password());
        var auth = auth();
        var previous = auth.login("admin", password());
        var clients = new ClientService(previous, clientRepository(), orderRepository());
        assertDoesNotThrow(clients::getClients);
        auth.logout();
        assertThrows(SecurityException.class, clients::getClients);
        var next = auth.login("admin", password());
        assertNotSame(previous, next);
        assertThrows(SecurityException.class, clients::getClients);
        assertDoesNotThrow(() -> new ClientService(next, clientRepository(), orderRepository()).getClients());
    }
}
