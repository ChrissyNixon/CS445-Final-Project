package edu.redhawk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReminderAcceptanceTest {

    private static final String CUSTOMER = "REMINDER_TEST_CUSTOMER";
    private static final String USERNAME = "reminder_test_student";

    @Test
    void AC_R1_savingAndRetrieving30Minutes() throws Exception {
        // Arrange
        try (Connection c = prepareUser(15)) {
            RedhawkScheduler.User user =
                    new RedhawkScheduler.User(USERNAME, "STUDENT",
                            "America/Chicago", 15);

            // Act
            RedhawkScheduler.settings(c, user,
                    Map.of("tz", "America/Chicago", "remind", "30"));

            // Assert
            assertEquals(30, readReminder());
        } finally {
            deleteUser();
        }
    }

    @Test
    void AC_R2_negativeOneIsRejected() throws Exception {
        // Arrange
        try (Connection c = prepareUser(30)) {
            RedhawkScheduler.User user =
                    new RedhawkScheduler.User(USERNAME, "STUDENT",
                            "America/Chicago", 30);

            // Act
            RedhawkScheduler.Http error = assertThrows(
                    RedhawkScheduler.Http.class,
                    () -> RedhawkScheduler.settings(c, user,
                            Map.of("tz", "America/Chicago", "remind", "-1")));

            // Assert
            assertEquals(ReminderService.RANGE_ERROR, error.getMessage());
            assertEquals(30, readReminder());
        } finally {
            deleteUser();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "10080, true",
            "10081, false"
    })
    void AC_R3_rangeBoundaryValidation(
            int reminder, boolean accepted) throws Exception {

        // Arrange
        try (Connection c = prepareUser(30)) {
            RedhawkScheduler.User user =
                    new RedhawkScheduler.User(USERNAME, "STUDENT",
                            "America/Chicago", 30);

            // Act and Assert
            if (accepted) {
                assertDoesNotThrow(() -> RedhawkScheduler.settings(c, user,
                        Map.of("tz", "America/Chicago",
                                "remind", String.valueOf(reminder))));
                assertEquals(reminder, readReminder());
            } else {
                RedhawkScheduler.Http error = assertThrows(
                        RedhawkScheduler.Http.class,
                        () -> RedhawkScheduler.settings(c, user,
                                Map.of("tz", "America/Chicago",
                                        "remind", String.valueOf(reminder))));
                assertEquals(ReminderService.RANGE_ERROR,
                        error.getMessage());
                assertEquals(30, readReminder());
            }
        } finally {
            deleteUser();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "5", "15", "30", "60", "1440"})
    void AC_R4_existingPresetRemindersStillWork(String preset)
            throws Exception {

        // Arrange
        try (Connection c = prepareUser(30)) {
            RedhawkScheduler.User user =
                    new RedhawkScheduler.User(USERNAME, "STUDENT",
                            "America/Chicago", 30);

            // Act
            RedhawkScheduler.settings(c, user,
                    Map.of("tz", "America/Chicago", "remind", preset));

            // Assert
            assertEquals(Integer.parseInt(preset), readReminder());
        } finally {
            deleteUser();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.5", "text"})
    void AC_R5_fractionOrTextIsRejectedWithoutChangingSetting(
            String invalidReminder) throws Exception {

        // Arrange
        try (Connection c = prepareUser(30)) {
            RedhawkScheduler.User user =
                    new RedhawkScheduler.User(USERNAME, "STUDENT",
                            "America/Chicago", 30);

            // Act
            RedhawkScheduler.Http error = assertThrows(
                    RedhawkScheduler.Http.class,
                    () -> RedhawkScheduler.settings(c, user,
                            Map.of("tz", "America/Chicago",
                                    "remind", invalidReminder)));

            // Assert
            assertEquals(ReminderService.INTEGER_ERROR, error.getMessage());
            assertEquals(30, readReminder());
        } finally {
            deleteUser();
        }
    }

    private static Connection prepareUser(int reminder) throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement customer =
                     c.prepareStatement("""
                             INSERT OR IGNORE INTO customers
                             (name, active)
                             VALUES (?, 1)
                             """)) {
            customer.setString(1, CUSTOMER);
            customer.executeUpdate();
        }

        try (Connection c = Database.getConnection();
             PreparedStatement user =
                     c.prepareStatement("""
                             INSERT OR REPLACE INTO users
                             (username, password_hash, role, customer,
                              active, tz, remind)
                             VALUES (?, 'testhash', 'STUDENT', ?, 1,
                                     'America/Chicago', ?)
                             """)) {
            user.setString(1, USERNAME);
            user.setString(2, CUSTOMER);
            user.setInt(3, reminder);
            user.executeUpdate();
        }

        return Database.getConnection();
    }

    private static int readReminder() throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement ps =
                     c.prepareStatement(
                             "SELECT remind FROM users WHERE username = ?")) {
            ps.setString(1, USERNAME);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static void deleteUser() throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement ps =
                     c.prepareStatement(
                             "DELETE FROM users WHERE username = ?")) {
            ps.setString(1, USERNAME);
            ps.executeUpdate();
        }

        try (Connection c = Database.getConnection();
             PreparedStatement ps =
                     c.prepareStatement(
                             "DELETE FROM customers WHERE name = ? "
                                     + "AND NOT EXISTS "
                                     + "(SELECT 1 FROM users "
                                     + "WHERE customer = ?)")) {
            ps.setString(1, CUSTOMER);
            ps.setString(2, CUSTOMER);
            ps.executeUpdate();
        }
    }
}
