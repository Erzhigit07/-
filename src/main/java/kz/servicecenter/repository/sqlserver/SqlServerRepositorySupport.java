package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.repository.StorageException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;

final class SqlServerRepositorySupport {
    private SqlServerRepositorySupport() { }

    static PreparedStatement prepare(Connection connection, String sql, Object... values) throws SQLException {
        PreparedStatement query = connection.prepareStatement(sql);
        try {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i];
                if (value == null) query.setNull(i + 1, Types.BIGINT);
                else if (value instanceof String text) query.setNString(i + 1, text);
                else if (value instanceof Long number) query.setLong(i + 1, number);
                else if (value instanceof Integer number) query.setInt(i + 1, number);
                else query.setObject(i + 1, value);
            }
            return query;
        } catch (SQLException | RuntimeException error) {
            try { query.close(); } catch (SQLException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    static long insertId(Connection connection, String sql, Object... values) throws SQLException {
        // Only our static single-row INSERT templates are accepted; parameters remain bound by JDBC.
        String output = "OUTPUT INSERTED.id";
        int position = sql.indexOf(output);
        if (position < 0 || position != sql.lastIndexOf(output)
                || !sql.substring(position + output.length()).stripLeading().startsWith("VALUES")) {
            throw new IllegalArgumentException("INSERT должен содержать один OUTPUT INSERTED.id перед VALUES.");
        }
        String batch = "DECLARE @generated_ids TABLE (id bigint NOT NULL);\n"
                + sql.substring(0, position) + output + " INTO @generated_ids(id)"
                + sql.substring(position + output.length())
                + ";\nSELECT id AS servicecenter_generated_id FROM @generated_ids;";
        try (var query = prepare(connection, batch, values)) {
            boolean hasRows = query.execute();
            Long insertedId = null;
            int generatedRows = 0;
            while (true) {
                if (hasRows) {
                    try (var rows = query.getResultSet()) {
                        var metadata = rows.getMetaData();
                        boolean generated = metadata.getColumnCount() == 1
                                && "servicecenter_generated_id".equals(metadata.getColumnLabel(1));
                        while (rows.next()) {
                            if (generated) {
                                generatedRows++;
                                long id = rows.getLong(1);
                                insertedId = rows.wasNull() ? null : id;
                            }
                        }
                    }
                } else if (query.getUpdateCount() == -1) {
                    break;
                }
                // Triggers can emit counts/results or deferred errors. Finish the whole batch before returning an ID.
                hasRows = query.getMoreResults(Statement.CLOSE_CURRENT_RESULT);
            }
            if (generatedRows != 1 || insertedId == null) {
                throw new SQLException("Не получен единственный идентификатор добавленной записи.");
            }
            return insertedId;
        }
    }

    static int execute(Connection connection, String sql, Object... values) throws SQLException {
        try (var query = prepare(connection, sql, values)) {
            return query.executeUpdate();
        }
    }

    static void rollback(Connection connection, Exception error) {
        try { connection.rollback(); } catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
    }

    static boolean isDuplicate(SQLException error) {
        for (SQLException current = error; current != null; current = current.getNextException()) {
            if (current.getErrorCode() == 2601 || current.getErrorCode() == 2627) return true;
        }
        return false;
    }

    static StorageException storageError(String message, SQLException error) {
        for (SQLException current = error; current != null; current = current.getNextException()) {
            if (current.getErrorCode() == 547) {
                return new StorageException(message + " Проверьте наличие связанных записей и допустимость значений.", error);
            }
            if (current.getErrorCode() == 1205 || current.getErrorCode() == 1222) {
                return new StorageException(message + " Данные заняты другой операцией. Обновите список и повторите действие.", error);
            }
        }
        return new StorageException(message, error);
    }
}
