
package edu.redhawk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.PBEKeySpec;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.SecretKeySpec;
import javax.crypto.SecretKey;

public class AdminService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final int ITERATIONS = 120000;
    private static final int KEY_LENGTH = 256;

    private static final Path BACKUP_DIRECTORY =
            Path.of("data", "backups");

    // --------------------------------------------------
    // PERMISSION CHECK
    // --------------------------------------------------

    private static void requireAdmin(String username)
            throws SQLException {

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement(
                     "SELECT role, active FROM users WHERE username = ?")) {

            p.setString(1, username);

            try (ResultSet rs = p.executeQuery()) {

                if (!rs.next()
                        || !rs.getString("role").equals("ADMIN")
                        || rs.getInt("active") != 1) {

                    throw new SecurityException(
                            "Administrator permission required."
                    );
                }
            }
        }
    }

    // --------------------------------------------------
    // AUDIT LOG
    // --------------------------------------------------

    private static void audit(
            Connection c,
            String actor,
            String action,
            String target,
            String details) throws SQLException {

        try (PreparedStatement p = c.prepareStatement("""
                INSERT INTO audit_log
                (actor, action, target, details)
                VALUES (?, ?, ?, ?)
                """)) {

            p.setString(1, actor);
            p.setString(2, action);
            p.setString(3, target);
            p.setString(4, details);

            p.executeUpdate();
        }
    }

    // --------------------------------------------------
    // PASSWORD HASHING
    // Compatible with the original RedhawkScheduler
    // PBKDF2WithHmacSHA256 password format.
    // --------------------------------------------------

    private static String hashPassword(String password)
            throws Exception {

        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);

        PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(),
                salt,
                ITERATIONS,
                KEY_LENGTH
        );

        try {
            byte[] hash = SecretKeyFactory
                    .getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();

            return Base64.getEncoder().encodeToString(salt)
                    + ":"
                    + Base64.getEncoder().encodeToString(hash);

        } finally {
            spec.clearPassword();
        }
    }

    // --------------------------------------------------
    // VIEW USER ACCOUNTS
    // --------------------------------------------------

    public static List<Map<String, Object>> listUsers(
            String administrator) throws SQLException {

        requireAdmin(administrator);

        List<Map<String, Object>> users = new ArrayList<>();

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement("""
                    SELECT username, role, customer, active,
                           tz, remind, created_at
                    FROM users
                    ORDER BY username
                    """);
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
    // Administrators can create student accounts.
    // Maintainers handle elevated roles.
    // --------------------------------------------------

    public static void createStudent(
            String administrator,
            String username,
            String password,
            String customer) throws Exception {

        requireAdmin(administrator);

        if (username == null || !username.matches("[A-Za-z0-9_-]{3,30}")) {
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

        String passwordHash = hashPassword(password);

        try (Connection c = Database.getConnection()) {

            c.setAutoCommit(false);

            try {

                // Verify customer exists and is active.
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT active FROM customers WHERE name = ?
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

                audit(c, administrator,
                        "CREATE_STUDENT",
                        username,
                        "Created student account for " + customer);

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

        Path backupPath = BACKUP_DIRECTORY.resolve(filename)
                .toAbsolutePath()
                .normalize();

        String escapedPath = backupPath.toString().replace("'", "''");

        try (Connection c = Database.getConnection();
             Statement s = c.createStatement()) {

            // Produce a consistent standalone SQLite backup.
            s.execute("VACUUM INTO '" + escapedPath + "'");
        }

        if (!Files.exists(backupPath) || Files.size(backupPath) == 0) {
            throw new SQLException("Backup file could not be created.");
        }

        try (Connection c = Database.getConnection()) {

            audit(c, administrator,
                    "CREATE_BACKUP",
                    filename,
                    "Full database backup created.");

            try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO backups
                    (filename, backup_type, created_by, status)
                    VALUES (?, 'FULL', ?, 'SUCCESS')
                    """)) {

                p.setString(1, backupPath.toString());
                p.setString(2, administrator);

                p.executeUpdate();
            }
        }

        return backupPath;
    }

    // --------------------------------------------------
    // RESTORE STUDENT PERSONAL EVENTS
    // Uses the latest successful full backup.
    // --------------------------------------------------

    public static int restoreStudentEvents(
            String administrator,
            String studentUsername) throws Exception {

        requireAdmin(administrator);

        if (studentUsername == null || studentUsername.isBlank()) {
            throw new IllegalArgumentException(
                    "Student username is required."
            );
        }

        String backupFilename;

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

            c.setAutoCommit(false);

            try {

                // Confirm the account exists and is a student.
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT role FROM users WHERE username = ?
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

                // Attach the selected backup database.
                try (PreparedStatement p = c.prepareStatement(
                        "ATTACH DATABASE ? AS backup_db")) {

                    p.setString(1, backupPath.toString());
                    p.execute();
                }

                int restored;

                try {

                    // Remove current personal events.
                    try (PreparedStatement p = c.prepareStatement("""
                            DELETE FROM events
                            WHERE owner = ? AND kind = 'PERSONAL'
                            """)) {

                        p.setString(1, studentUsername);
                        p.executeUpdate();
                    }

                    // Restore personal events from backup.
                    try (PreparedStatement p = c.prepareStatement("""
                            INSERT INTO events
                            (owner, title, kind, date, time, minutes,
                             repeat, until, priority, attendees)
                            SELECT owner, title, kind, date, time, minutes,
                                   repeat, until, priority, attendees
                            FROM backup_db.events
                            WHERE owner = ? AND kind = 'PERSONAL'
                            """)) {

                        p.setString(1, studentUsername);
                        restored = p.executeUpdate();
                    }

                } finally {
                    try (Statement s = c.createStatement()) {
                        s.execute("DETACH DATABASE backup_db");
                    }
                }

                audit(c, administrator,
                        "RESTORE_STUDENT_EVENTS",
                        studentUsername,
                        "Restored " + restored
                                + " personal events from " + backupPath.getFileName());

                c.commit();

                return restored;

            } catch (Exception e) {
                c.rollback();
                throw e;

            } finally {
                c.setAutoCommit(true);
            }
        }
    }
}
