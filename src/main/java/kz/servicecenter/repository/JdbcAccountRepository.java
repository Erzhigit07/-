package kz.servicecenter.repository;

import kz.servicecenter.model.Client;
import kz.servicecenter.repository.sqlite.Database;
import kz.servicecenter.repository.sqlserver.SqlServerDatabase;
import kz.servicecenter.security.Account;
import kz.servicecenter.security.Role;
import java.sql.*;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Common account storage; only transaction locks and generated client ids differ by backend. */
public final class JdbcAccountRepository implements AccountRepository {
    @FunctionalInterface private interface Connections { Connection open() throws SQLException; }
    private final Connections connections;
    private final boolean sqlServer;

    public JdbcAccountRepository(Database database) { connections = database::connect; sqlServer = false; }
    public JdbcAccountRepository(SqlServerDatabase database) { connections = database::connect; sqlServer = true; }

    @Override public void registerUser(String login, String passwordHash, Client newClient) {
        if (newClient.id() != 0) throw new IllegalArgumentException("Регистрация требует нового профиля.");
        try (var connection = connections.open()) {
            beginLocked(connection);
            try {
                long clientId;
                // Insert, never resolve/reuse an existing contact. Duplicate contact rolls back registration.
                String sql = sqlServer
                        ? "INSERT INTO clients(name,phone) VALUES (?,?); SELECT CONVERT(bigint,SCOPE_IDENTITY())"
                        : "INSERT INTO clients(name,phone) VALUES (?,?)";
                try (var query = connection.prepareStatement(sql)) {
                    text(query, 1, newClient.name()); text(query, 2, newClient.phone());
                    if (sqlServer) {
                        boolean result = query.execute();
                        Long generated = null;
                        while (true) {
                            if (result) try (var rows = query.getResultSet()) {
                                if (rows.next()) generated = rows.getLong(1);
                            }
                            else if (query.getUpdateCount() == -1) break;
                            result = query.getMoreResults();
                        }
                        if (generated == null) throw new SQLException("Не получен идентификатор профиля.");
                        clientId = generated;
                    } else {
                        query.executeUpdate();
                        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
                            if (!rows.next()) throw new SQLException("Не получен идентификатор профиля.");
                            clientId = rows.getLong(1);
                        }
                    }
                }
                insert(connection, login, passwordHash, Role.USER, clientId);
                connection.commit();
            } catch (SQLException | RuntimeException error) { connection.rollback(); throw error; }
        } catch (SQLException error) { throw registrationError(error); }
    }

    @Override public void createFirstAdmin(String login, String passwordHash) {
        try (var connection = connections.open()) {
            beginLocked(connection);
            try {
                if (hasAdmin(connection)) throw new IllegalStateException("Администратор уже создан. Войдите с его учётной записью.");
                insert(connection, login, passwordHash, Role.ADMIN, null);
                connection.commit();
            } catch (SQLException | RuntimeException error) { connection.rollback(); throw error; }
        } catch (SQLException error) { throw registrationError(error); }
    }

    @Override public boolean hasAdmin() {
        try (var connection = connections.open()) { return hasAdmin(connection); }
        catch (SQLException error) { throw new StorageException("Не удалось проверить настройку администратора.", error); }
    }

    private boolean hasAdmin(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT COUNT(*) FROM user_accounts WHERE role='ADMIN'");
             var rows = query.executeQuery()) { return rows.next() && rows.getLong(1) > 0; }
    }

    @Override public Optional<Account> attemptLogin(String login, Predicate<String> passwordMatches, long nowMillis) {
        try (var connection = connections.open()) {
            beginLocked(connection);
            try {
                Account account = null;
                String hash = null;
                int attempts = 0;
                long lockedUntil = 0;
                try (var query = connection.prepareStatement(
                        "SELECT id,login,role,client_id,password_hash,failed_attempts,locked_until FROM user_accounts WHERE login=?")) {
                    text(query, 1, login);
                    try (var rows = query.executeQuery()) {
                        if (rows.next()) {
                            long client = rows.getLong("client_id");
                            Long clientId = rows.wasNull() ? null : client;
                            account = new Account(rows.getString("id"), rows.getString("login"), Role.valueOf(rows.getString("role")), clientId);
                            hash = rows.getString("password_hash");
                            attempts = rows.getInt("failed_attempts");
                            lockedUntil = rows.getLong("locked_until");
                        }
                    }
                }
                boolean matches = passwordMatches.test(hash);
                boolean success = account != null && lockedUntil <= nowMillis && matches;
                if (account != null && lockedUntil <= nowMillis) {
                    int failures = success ? 0 : (lockedUntil > 0 ? 0 : attempts) + 1;
                    try (var query = connection.prepareStatement("UPDATE user_accounts SET failed_attempts=?,locked_until=? WHERE id=?")) {
                        query.setInt(1, failures);
                        query.setLong(2, failures >= 5 ? nowMillis + 30_000 : 0);
                        text(query, 3, account.id());
                        query.executeUpdate();
                    }
                }
                connection.commit();
                return success ? Optional.of(account) : Optional.empty();
            } catch (SQLException | RuntimeException error) { connection.rollback(); throw error; }
        } catch (SQLException error) { throw new StorageException("Не удалось выполнить вход. Проверьте подключение к базе.", error); }
    }

    private void beginLocked(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        if (sqlServer) connection.setSavepoint();
        try (var statement = connection.createStatement()) {
            statement.execute(sqlServer ? """
                    DECLARE @result int;
                    EXEC @result=sys.sp_getapplock @Resource=N'kz.servicecenter.accounts',
                      @LockMode='Exclusive', @LockOwner='Transaction', @LockTimeout=15000;
                    IF @result<0 THROW 51060,N'Повторите операцию позже.',1;
                    """ : "UPDATE user_accounts SET failed_attempts=failed_attempts WHERE 1=0");
        }
    }

    private void insert(Connection connection, String login, String hash, Role role, Long clientId) throws SQLException {
        try (var query = connection.prepareStatement(
                "INSERT INTO user_accounts(id,login,password_hash,role,client_id,failed_attempts,locked_until) VALUES (?,?,?,?,?,0,0)")) {
            text(query, 1, UUID.randomUUID().toString()); text(query, 2, login); text(query, 3, hash); text(query, 4, role.name());
            if (clientId == null) query.setNull(5, Types.BIGINT); else query.setLong(5, clientId);
            query.executeUpdate();
        }
    }

    private void text(PreparedStatement query, int index, String value) throws SQLException {
        if (sqlServer) query.setNString(index, value); else query.setString(index, value);
    }

    private RuntimeException registrationError(SQLException error) {
        if (error.getErrorCode() == 19 || error.getErrorCode() == 2601 || error.getErrorCode() == 2627) {
            return new IllegalArgumentException("Регистрация не выполнена: логин или контактные данные уже используются. "
                    + "Выберите другой логин; для существующего профиля обратитесь к администратору.");
        }
        return new StorageException("Не удалось сохранить учётную запись.", error);
    }
}
