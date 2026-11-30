
package edu.redhawk;

import java.nio.file.Files;
import java.nio.file.Path;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AdminService {

    private static final Path BACKUP_DIRECTORY =
            Path.of("data", "backups");

    // Check administrator permissions.
    private static void requireAdmin(String username)
            throws SQLException {

        if (username == null || username.isBlank()) {
            throw new SecurityException(
                    "Administrator permission required."
            );
        }

        String sql = """
                SELECT role, active
                FROM users
                WHERE username = ?
                """;

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement(sql)) {

            p.setString(1, username);

            try (ResultSet rs = p.executeQuery()) {

                if (!rs.next()
                        || !"ADMIN".equals(rs.getString("role"))
                        || rs.getInt("active") != 1) {

                    throw new SecurityException(
                            "Administrator permission required."
                    );
                }
            }
        }
    }

    // Write an audit log entry.
    private static void audit(
            Connection c,
            String actor,
            String action,
            String target,
            String details) throws SQLException {

        String sql = """
                INSERT INTO audit_log
                (actor, action, target, details)
                VALUES (?, ?, ?, ?)
                """;

        try (PreparedStatement p = c.prepareStatement(sql)) {

            p.setString(1, actor);
            p.setString(2, action);
            p.setString(3, target);
            p.setString(4, details);

            p.executeUpdate();
        }
    }

    // --------------------------------------------------
    // VIEW USER ACCOUNTS
    // --------------------------------------------------

    public static List<Map<String, Object>> listUsers(
            String administrator) throws SQLException {

        requireAdmin(administrator);

        List<Map<String, Object>> users = new ArrayList<>();

        String sql = """
                SELECT username, role, customer, active,
                       tz, remind, created_at
                FROM users
                ORDER BY username
                """;

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement(sql);
             ResultSet rs = p.executeQuery()) {

            while (rs.next()) {

                Map<String, Object> user = new LinkedHashMap<>();

                user.put("username", rs.getString("username"));
                user.put("role", rs.getString("role"));
                user.put("customer", rs.getString("customer"));
                user.put("active", rs.getInt("active") == 1);
                user.put("timezone", rs.getString("tz"));
                user.put("remind", rs.getInt("remind"));
                user.put("createdAt", rs.getString("created_at"));

                users.add(user);
            }
        }

        return users;
    }

    // --------------------------------------------------
    // CREATE STUDENT ACCOUNT
    // --------------------------------------------------

    public static void createStudent(
            String administrator,
            String username,
            String password,
            String customer) throws Exception {

        requireAdmin(administrator);

        if (username == null
                || !username.matches("[A-Za-z0-9_-]{3,30}")) {

            throw new IllegalArgumentException(
                    "Username must contain 3-30 letters, numbers, underscores or hyphens."
            );
        }

        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException(
                    "Password must contain at least 8 characters."
            );
        }

        if (customer == null || customer.isBlank()) {
            throw new IllegalArgumentException(
                    "A customer must be selected."
            );
        }

        // Use the same password utility as the login system.
        String passwordHash = PasswordUtil.hash(password);

        try (Connection c = Database.getConnection()) {

            c.setAutoCommit(false);

            try {

                // Check that the customer exists and is active.
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT active
                        FROM customers
                        WHERE name = ?
                        """)) {

                    p.setString(1, customer);

                    try (ResultSet rs = p.executeQuery()) {

                        if (!rs.next() || rs.getInt("active") != 1) {
                            throw new IllegalArgumentException(
                                    "Customer does not exist or is inactive."
                            );
                        }
                    }
                }

                // Create the student.
                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO users
                        (username, password_hash, role, customer)
                        VALUES (?, ?, 'STUDENT', ?)
                        """)) {

                    p.setString(1, username);
                    p.setString(2, passwordHash);
                    p.setString(3, customer);

                    p.executeUpdate();
                }

                audit(
                        c,
                        administrator,
                        "CREATE_STUDENT",
                        username,
                        "Created student account for " + customer
                );

                c.commit();

            } catch (Exception e) {

                c.rollback();
                throw e;

            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    // --------------------------------------------------
    // CREATE FULL DATABASE BACKUP
    // --------------------------------------------------

    public static Path createBackup(
            String administrator) throws Exception {

        requireAdmin(administrator);

        Files.createDirectories(BACKUP_DIRECTORY);

        String timestamp = LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
        );

        String filename = "redhawk-backup-" + timestamp + ".db";

        Path backupPath = BACKUP_DIRECTORY
                .resolve(filename)
                .toAbsolutePath()
                .normalize();

        String escapedPath =
                backupPath.toString().replace("'", "''");

        // Create a consistent standalone SQLite backup.
        try (Connection c = Database.getConnection();
             Statement s = c.createStatement()) {

            s.execute("VACUUM INTO '" + escapedPath + "'");
        }

        if (!Files.isRegularFile(backupPath)
                || Files.size(backupPath) == 0) {

            throw new SQLException(
                    "Backup file could not be created."
            );
        }

        // Record the backup and audit entry.
        try (Connection c = Database.getConnection()) {

            c.setAutoCommit(false);

            try {

                audit(
                        c,
                        administrator,
                        "CREATE_BACKUP",
                        filename,
                        "Full database backup created."
                );

                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO backups
                        (filename, backup_type, created_by, status)
                        VALUES (?, 'FULL', ?, 'SUCCESS')
                        """)) {

                    p.setString(1, backupPath.toString());
                    p.setString(2, administrator);

                    p.executeUpdate();
                }

                c.commit();

            } catch (Exception e) {
                c.rollback();
                throw e;

            } finally {
                c.setAutoCommit(true);
            }
        }

        return backupPath;
    }

    // --------------------------------------------------
    // RESTORE STUDENT PERSONAL EVENTS
    // --------------------------------------------------

    public static int restoreStudentEvents(
            String administrator,
            String studentUsername) throws Exception {

        requireAdmin(administrator);

        if (studentUsername == null
                || studentUsername.isBlank()) {

            throw new IllegalArgumentException(
                    "Student username is required."
            );
        }

        String backupFilename;

        // Find the latest successful full backup.
        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement("""
                    SELECT filename
                    FROM backups
                    WHERE backup_type = 'FULL'
                      AND status = 'SUCCESS'
                    ORDER BY id DESC
                    LIMIT 1
                    """);
             ResultSet rs = p.executeQuery()) {

            if (!rs.next()) {
                throw new IllegalStateException(
                        "No successful backup is available."
                );
            }

            backupFilename = rs.getString("filename");
        }

        Path backupPath = Path.of(backupFilename)
                .toAbsolutePath()
                .normalize();

        Path allowedDirectory = BACKUP_DIRECTORY
                .toAbsolutePath()
                .normalize();

        if (!backupPath.startsWith(allowedDirectory)
                || !Files.isRegularFile(backupPath)) {

            throw new SecurityException(
                    "Backup file is missing or outside the backup directory."
            );
        }

        try (Connection c = Database.getConnection()) {

            // Attach the backup before beginning the transaction.
            try (PreparedStatement p = c.prepareStatement(
                    "ATTACH DATABASE ? AS backup_db")) {

                p.setString(1, backupPath.toString());
                p.execute();
            }

            int restored;

            try {

                c.setAutoCommit(false);

                // Verify the student account.
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT role
                        FROM users
                        WHERE username = ?
                        """)) {

                    p.setString(1, studentUsername);

                    try (ResultSet rs = p.executeQuery()) {

                        if (!rs.next()
                                || !"STUDENT".equals(rs.getString("role"))) {

                            throw new IllegalArgumentException(
                                    "A valid student account is required."
                            );
                        }
                    }
                }

                // Remove the current personal events.
                try (PreparedStatement p = c.prepareStatement("""
                        DELETE FROM events
                        WHERE owner = ?
                          AND kind = 'PERSONAL'
                        """)) {

                    p.setString(1, studentUsername);
                    p.executeUpdate();
                }

                // Restore personal events from the backup.
                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO events
                        (owner, title, kind, date, time, minutes,
                         repeat, until, priority, attendees)
                        SELECT owner, title, kind, date, time, minutes,
                               repeat, until, priority, attendees
                        FROM backup_db.events
                        WHERE owner = ?
                          AND kind = 'PERSONAL'
                        """)) {

                    p.setString(1, studentUsername);
                    restored = p.executeUpdate();
                }

                audit(
                        c,
                        administrator,
                        "RESTORE_STUDENT_EVENTS",
                        studentUsername,
                        "Restored " + restored
                                + " personal events from "
                                + backupPath.getFileName()
                );

                c.commit();

            } catch (Exception e) {

                c.rollback();
                throw e;

            } finally {
                c.setAutoCommit(true);
            }

            // Detach after the transaction has finished.
            try (Statement s = c.createStatement()) {
                s.execute("DETACH DATABASE backup_db");
            }

            return restored;
        }
    }
}
