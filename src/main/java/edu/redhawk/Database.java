
package edu.redhawk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public final class Database {

    private static final String DATABASE_DIRECTORY = "data";
    private static final String DATABASE_FILE = "data/redhawk.db";

    private static final String DATABASE_URL =
            "jdbc:sqlite:" + DATABASE_FILE;

    private Database() {
        // Utility class
    }

    // --------------------------------------------------
    // DATABASE CONNECTION
    // --------------------------------------------------

    public static Connection getConnection() throws SQLException {

        Connection connection =
                DriverManager.getConnection(DATABASE_URL);

        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        }

        return connection;
    }

    // --------------------------------------------------
    // DATABASE INITIALIZATION
    // --------------------------------------------------

    public static void initialize() throws Exception {

        Files.createDirectories(Path.of(DATABASE_DIRECTORY));
        Files.createDirectories(Path.of(DATABASE_DIRECTORY, "backups"));
        Files.createDirectories(Path.of("distributions"));

        Class.forName("org.sqlite.JDBC");

        try (Connection connection = getConnection();
             Statement statement = connection.createStatement()) {

            // USERS
            statement.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    username TEXT PRIMARY KEY,
                    password_hash TEXT NOT NULL,
                    role TEXT NOT NULL DEFAULT 'STUDENT',
                    customer TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    tz TEXT NOT NULL DEFAULT 'America/Chicago',
                    remind INTEGER NOT NULL DEFAULT 30,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY(customer)
                        REFERENCES customers(name)
                )
            """);

            // CUSTOMERS
            statement.execute("""
                CREATE TABLE IF NOT EXISTS customers (
                    name TEXT PRIMARY KEY,
                    active INTEGER NOT NULL DEFAULT 1,
                    version TEXT DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                )
            """);

            // CALENDAR EVENTS
            statement.execute("""
                CREATE TABLE IF NOT EXISTS events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner TEXT NOT NULL,
                    title TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    date TEXT NOT NULL,
                    time TEXT NOT NULL,
                    minutes INTEGER NOT NULL,
                    repeat TEXT NOT NULL DEFAULT 'NONE',
                    until TEXT NOT NULL DEFAULT '',
                    priority INTEGER NOT NULL DEFAULT 1,
                    attendees TEXT NOT NULL DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY(owner) REFERENCES users(username)
                )
            """);

            // DISTRIBUTION HISTORY
            statement.execute("""
                CREATE TABLE IF NOT EXISTS distributions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    customer TEXT NOT NULL,
                    version TEXT NOT NULL,
                    folder TEXT NOT NULL,
                    created_by TEXT NOT NULL,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY(customer) REFERENCES customers(name)
                )
            """);

            // APPLICATION UPDATE HISTORY
            statement.execute("""
                CREATE TABLE IF NOT EXISTS updates (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    version TEXT NOT NULL,
                    description TEXT DEFAULT '',
                    created_by TEXT NOT NULL,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                )
            """);

            // BACKUP HISTORY
            statement.execute("""
                CREATE TABLE IF NOT EXISTS backups (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    filename TEXT NOT NULL,
                    backup_type TEXT NOT NULL DEFAULT 'FULL',
                    created_by TEXT NOT NULL,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    status TEXT NOT NULL DEFAULT 'SUCCESS'
                )
            """);

            // ADMINISTRATIVE AUDIT LOG
            statement.execute("""
                CREATE TABLE IF NOT EXISTS audit_log (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    actor TEXT NOT NULL,
                    action TEXT NOT NULL,
                    target TEXT DEFAULT '',
                    details TEXT DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                )
            """);

            // LOGIN / SESSION HISTORY
            statement.execute("""
                CREATE TABLE IF NOT EXISTS sessions_log (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT,
                    action TEXT,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                )
            """);

            // PERFORMANCE INDEXES
            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_events_owner
                ON events(owner)
            """);

            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_events_date
                ON events(date)
            """);

            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_users_customer
                ON users(customer)
            """);

            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_audit_created
                ON audit_log(created_at)
            """);

            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_distribution_customer
                ON distributions(customer)
            """);

            statement.execute("""
                CREATE INDEX IF NOT EXISTS idx_backups_created
                ON backups(created_at)
            """);
        }

        System.out.println("Database initialized successfully.");
    }

    // --------------------------------------------------
    // DATABASE HEALTH CHECK
    // --------------------------------------------------

    public static boolean isConnected() {

        try (Connection connection = getConnection()) {
            return connection.isValid(3);
        } catch (SQLException e) {
            System.err.println(
                    "Database connection failed: " + e.getMessage()
            );
            return false;
        }
    }
}
