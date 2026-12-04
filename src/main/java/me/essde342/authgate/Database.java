package me.essde342.authgate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import java.util.UUID;

final class Database implements AutoCloseable {
    private final Path databasePath;
    private Connection connection;

    Database(Path databasePath) {
        this.databasePath = databasePath;
    }

    synchronized void open() throws Exception {
        Files.createDirectories(databasePath.getParent());
        Class.forName("org.sqlite.JDBC");
        connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath.toAbsolutePath());

        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS accounts (
                        uuid TEXT PRIMARY KEY NOT NULL,
                        player_name TEXT NOT NULL,
                        salt TEXT NOT NULL,
                        password_hash TEXT NOT NULL,
                        iterations INTEGER NOT NULL,
                        created_at INTEGER NOT NULL
                    )
                    """);
        }
    }

    synchronized Optional<Account> findAccount(UUID playerId) throws SQLException {
        ensureOpen();

        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT player_name, salt, password_hash, iterations FROM accounts WHERE uuid = ?"
        )) {
            statement.setString(1, playerId.toString());

            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }

                return Optional.of(new Account(
                        result.getString("player_name"),
                        result.getString("salt"),
                        result.getString("password_hash"),
                        result.getInt("iterations")
                ));
            }
        }
    }

    synchronized boolean createAccount(
            UUID playerId,
            String playerName,
            String salt,
            String passwordHash,
            int iterations
    ) throws SQLException {
        ensureOpen();

        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT OR IGNORE INTO accounts
                    (uuid, player_name, salt, password_hash, iterations, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, playerName);
            statement.setString(3, salt);
            statement.setString(4, passwordHash);
            statement.setInt(5, iterations);
            statement.setLong(6, System.currentTimeMillis());
            return statement.executeUpdate() == 1;
        }
    }

    private void ensureOpen() throws SQLException {
        if (connection == null || connection.isClosed()) {
            throw new SQLException("Database connection is closed");
        }
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException exception) {
                // There is nothing useful to do during plugin shutdown.
            }
        }
    }
}
