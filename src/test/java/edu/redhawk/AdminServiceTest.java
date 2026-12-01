
package edu.redhawk;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;

import static org.junit.jupiter.api.Assertions.*;

class AdminServiceTest {

    @BeforeAll
    static void initializeDatabase() throws Exception {
        Database.initialize();

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement("""
                 INSERT OR IGNORE INTO customers (name, active)
                 VALUES ('TEST_CUSTOMER', 1)
                 """)) {
            p.executeUpdate();
        }

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement("""
                 INSERT OR IGNORE INTO users
                 (username, password_hash, role, customer)
                 VALUES ('testadmin', 'testhash', 'ADMIN',
                         'TEST_CUSTOMER')
                 """)) {
            p.executeUpdate();
        }

        try (Connection c = Database.getConnection();
             PreparedStatement p = c.prepareStatement("""
                 INSERT OR IGNORE INTO users
                 (username, password_hash, role, customer)
                 VALUES ('teststudent', 'testhash', 'STUDENT',
                         'TEST_CUSTOMER')
                 """)) {
            p.executeUpdate();
        }
    }

    @Test
    void TC01_nullAdministratorIsRejected() {
        assertThrows(SecurityException.class,
                () -> AdminService.listUsers(null));
    }

    @Test
    void TC02_blankAdministratorIsRejected() {
        assertThrows(SecurityException.class,
                () -> AdminService.listUsers(""));
    }

    @Test
    void TC03_studentCannotAccessAdminFunctions() {
        assertThrows(SecurityException.class,
                () -> AdminService.listUsers("teststudent"));
    }

    @Test
    void TC04_adminCanListUsers() throws Exception {
        var users = AdminService.listUsers("testadmin");

        assertNotNull(users);
        assertTrue(users.stream().anyMatch(
                user -> "teststudent".equals(user.get("username"))));
    }

    @Test
    void TC05_adminCanCreateStudent() throws Exception {
        String username = "student" +
                System.currentTimeMillis();

        assertDoesNotThrow(() ->
                AdminService.createStudent(
                        "testadmin",
                        username,
                        "TestPass123",
                        "TEST_CUSTOMER"));
    }

    @Test
    void TC06_shortPasswordIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.createStudent(
                        "testadmin",
                        "anotherstudent",
                        "short",
                        "TEST_CUSTOMER"));
    }

    @Test
    void TC07_invalidUsernameIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.createStudent(
                        "testadmin",
                        "ab",
                        "TestPass123",
                        "TEST_CUSTOMER"));
    }

    @Test
    void TC08_blankCustomerIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.createStudent(
                        "testadmin",
                        "validstudent",
                        "TestPass123",
                        ""));
    }

    @Test
    void TC09_adminCanCreateBackup() throws Exception {
        Path backup = AdminService.createBackup("testadmin");

        assertTrue(Files.exists(backup));
        assertTrue(Files.size(backup) > 0);
    }

    @Test
    void TC10_nullStudentUsernameIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.restoreStudentEvents(
                        "testadmin", null));
    }

    @Test
    void TC11_blankStudentUsernameIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.restoreStudentEvents(
                        "testadmin", ""));
    }

    @Test
    void TC12_nonexistentStudentIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.restoreStudentEvents(
                        "testadmin", "missingstudent"));
    }

    @Test
    void TC13_adminCannotRestoreEventsForAnotherAdmin() {
        assertThrows(IllegalArgumentException.class,
                () -> AdminService.restoreStudentEvents(
                        "testadmin", "testadmin"));
    }

    @Test
    void TC14_studentCanRestoreEventsAfterBackup()
            throws Exception {
        AdminService.createBackup("testadmin");

        int restored = AdminService.restoreStudentEvents(
                "testadmin", "teststudent");

        assertTrue(restored >= 0);
    }
}
