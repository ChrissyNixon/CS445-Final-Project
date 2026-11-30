
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;

public final class Database {

    private static final String DB_URL =
        "jdbc:sqlite:data/redhawk.db";

    private Database() {
    }

    public static Connection connect() throws SQLException {
        Connection connection =
            DriverManager.getConnection(DB_URL);

        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        }

        return connection;
    }

    public static void initialize() throws Exception {

        Files.createDirectories(Path.of("data"));
        Files.createDirectories(Path.of("data/backups"));

        Class.forName("org.sqlite.JDBC");

        try (Connection connection = connect();
             Statement statement = connection.createStatement()) {

            statement.execute("""
                CREATE TABLE IF NOT EXISTS customers (
                    name TEXT PRIMARY KEY,
                    active INTEGER NOT NULL DEFAULT 1,
                    version TEXT DEFAULT '1.0.0'
                )
            """);

            statement.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    username TEXT PRIMARY KEY,
                    password_hash TEXT NOT NULL,
                    role TEXT NOT NULL,
                    customer TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    tz TEXT NOT NULL DEFAULT 'America/Chicago',
                    remind INTEGER NOT NULL DEFAULT 30,
                    FOREIGN KEY(customer)
                        REFERENCES customers(name)
                )
            """);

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
                    until_date TEXT NOT NULL DEFAULT '',
                    priority INTEGER NOT NULL DEFAULT 1,
                    attendees TEXT NOT NULL DEFAULT '',
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY(owner)
                        REFERENCES users(username)
                        ON DELETE CASCADE
                )
            """);

            statement.execute("""
                CREATE TABLE IF NOT EXISTS sessions_log (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT,
                    action TEXT,
                    created_at TEXT DEFAULT CURRENT_TIMESTAMP
                )
            """);
        }

        seedDemoData();
    }

    private static void seedDemoData() throws Exception {

        try (Connection connection = connect()) {

            try (PreparedStatement statement =
                    connection.prepareStatement("""
                        INSERT OR IGNORE INTO customers
                        (name, active, version)
                        VALUES (?, 1, '1.0.0')
                    """)) {

                statement.setString(1, "SEMO");
                statement.executeUpdate();

                statement.setString(1, "SYSTEM");
                statement.executeUpdate();
            }

            String[][] accounts = {
                {"student1", "STUDENT", "SEMO"},
                {"student2", "STUDENT", "SEMO"},
                {"professor1", "PROFESSOR", "SEMO"},
                {"organizer1", "ORGANIZER", "SEMO"},
                {"admin1", "ADMIN", "SEMO"},
                {"maintainer1", "MAINTAINER", "SYSTEM"}
            };

            for (String[] account : accounts) {

                try (PreparedStatement statement =
                        connection.prepareStatement("""
                            INSERT OR IGNORE INTO users
                            (username, password_hash, role, customer)
                            VALUES (?, ?, ?, ?)
                        """)) {

                    statement.setString(1, account[0]);
                    statement.setString(
                        2,
                        PasswordUtil.hash("Redhawk#2026")
                    );
                    statement.setString(3, account[1]);
                    statement.setString(4, account[2]);

                    statement.executeUpdate();
                }
            }
        }
    }
}

