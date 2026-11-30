
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

public class RedhawkScheduler {

    private static final int PORT = 8080;
    private static final String DB_URL = "jdbc:sqlite:data/redhawk.db";
    private static final String APP_VERSION = "1.0.0";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Map<String, String> SESSIONS =
            new ConcurrentHashMap<>();

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ISO_LOCAL_DATE;

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(Path.of("data", "backups"));

        Class.forName("org.sqlite.JDBC");
        initializeDatabase();

        HttpServer server = HttpServer.create(
                new InetSocketAddress(PORT), 0);

        server.createContext("/", RedhawkScheduler::handle);
        server.setExecutor(Executors.newCachedThreadPool());

        server.start();

        System.out.println("======================================");
        System.out.println(" REDHAWK STUDENT SCHEDULER");
        System.out.println(" Server running at http://localhost:" + PORT);
        System.out.println(" Database: data/redhawk.db");
        System.out.println("======================================");
    }

    // --------------------------------------------------
    // DATABASE
    // --------------------------------------------------

    private static Connection db() throws SQLException {
        return DriverManager.getConnection(DB_URL);
    }

    private static void initializeDatabase() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement()) {

            s.execute("PRAGMA foreign_keys = ON");

            s.execute("""
                CREATE TABLE IF NOT EXISTS customers (
                    name TEXT PRIMARY KEY,
                    active INTEGER NOT NULL DEFAULT 1,
                    version TEXT DEFAULT ''
                )
            """);

            s.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    username TEXT PRIMARY KEY,
                    password_hash TEXT NOT NULL,
                    role TEXT NOT NULL,
                    customer TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    tz TEXT NOT NULL DEFAULT 'America/Chicago',
                    remind INTEGER NOT NULL DEFAULT 30,
                    FOREIGN KEY(customer) REFERENCES customers(name)
                )
            """);

            s.execute("""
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
                    attendees TEXT NOT NULL DEFAULT ''
                )
            """);

            s.execute("""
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
        try (Connection c = db()) {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT OR IGNORE INTO customers(name,active,version) VALUES(?,1,?)")) {
                p.setString(1, "SEMO");
                p.setString(2, APP_VERSION);
                p.executeUpdate();

                p.setString(1, "SYSTEM");
                p.setString(2, APP_VERSION);
                p.executeUpdate();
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
                try (PreparedStatement p = c.prepareStatement("""
                    INSERT OR IGNORE INTO users
                    (username,password_hash,role,customer)
                    VALUES(?,?,?,?)
                """)) {
                    p.setString(1, account[0]);
                    p.setString(2, hashPassword("Redhawk#2026"));
                    p.setString(3, account[1]);
                    p.setString(4, account[2]);
                    p.executeUpdate();
                }
            }
        }
    }

    // --------------------------------------------------
    // PASSWORD SECURITY
    // --------------------------------------------------

    private static String hashPassword(String password) throws Exception {
        byte[] salt = new byte[16];
        SecureRandom.getInstanceStrong().nextBytes(salt);

        PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(), salt, 120000, 256);

        byte[] hash = SecretKeyFactory.getInstance(
                "PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();

        return Base64.getEncoder().encodeToString(salt)
                + ":" + Base64.getEncoder().encodeToString(hash);
    }

    private static boolean verifyPassword(
            String password, String stored) throws Exception {

        String[] parts = stored.split(":");
        if (parts.length != 2) return false;

        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expected = Base64.getDecoder().decode(parts[1]);

        PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(), salt, 120000, 256);

        byte[] actual = SecretKeyFactory.getInstance(
                "PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();

        return MessageDigest.isEqual(expected, actual);
    }

    // --------------------------------------------------
    // HTTP SERVER AND ROUTING
    // --------------------------------------------------

    private static void handle(HttpExchange x) throws IOException {
        try {
            String path = x.getRequestURI().getPath();
            String method = x.getRequestMethod();

            if (path.equals("/") || path.equals("/index.html")) {
                serveIndex(x);
                return;
            }

            if (!path.startsWith("/api/")) {
                send(x, 404, error("Not found"));
                return;
            }

            Map<String, String> q =
                    parseQuery(x.getRequestURI().getRawQuery());

            Map<String, String> b =
                    method.equals("POST") ? readBody(x) : new HashMap<>();

            if (path.equals("/api/login")) {
                login(x, b);
                return;
            }

            if (path.equals("/api/logout")) {
                logout(x);
                return;
            }

            String username = currentUser(x);

            if (username == null) {
                send(x, 401, error("Please sign in."));
                return;
            }

            Map<String, Object> user = getUser(username);

            if (user == null) {
                send(x, 401, error("Account not found."));
                return;
            }

            if (path.equals("/api/me")) {
                send(x, 200, user);
                return;
            }

            switch (path) {
                case "/api/events" -> {
                    if (method.equals("POST")) {
                        saveEvent(x, username, user, b);
                    } else {
                        listEvents(x, username, user, q);
                    }
                }

                case "/api/events/update" ->
                        saveEvent(x, username, user, b);

                case "/api/events/get" ->
                        getEvent(x, username, q);

                case "/api/events/delete" ->
                        deleteEvent(x, username, b);

                case "/api/settings" ->
                        saveSettings(x, username, b);

                case "/api/reminders" ->
                        reminders(x, username);

                case "/api/backup" ->
                        backup(x, user);

                case "/api/restore" ->
                        restore(x, user, b);

                case "/api/users" ->
                        users(x, user);

                case "/api/users/create" ->
                        createUser(x, user, b);

                case "/api/users/role" ->
                        changeRole(x, user, b);

                case "/api/users/active" ->
                        changeUserStatus(x, user, b);

                case "/api/customers" ->
                        customers(x, user);

                case "/api/access" ->
                        changeCustomerAccess(x, user, b);

                case "/api/distribute" ->
                        distribute(x, user, b);

                case "/api/update" ->
                        updateCustomers(x, user);

                case "/api/register" ->
                        send(x, 403
