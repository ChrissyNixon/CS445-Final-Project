package edu.redhawk;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EventAcceptanceTest {

    private static final String CUSTOMER = "EVENT_ACCEPTANCE_CUSTOMER";
    private static final String STUDENT_NAME = "event_acceptance_student";
    private static final String PROFESSOR_NAME = "event_acceptance_professor";
    private static final LocalDate EVENT_DATE = LocalDate.of(2099, 1, 5);
    private static final String TIME_ZONE = "America/Chicago";

    private static final RedhawkScheduler.User STUDENT =
            new RedhawkScheduler.User(
                    STUDENT_NAME, "STUDENT", TIME_ZONE, 30);
    private static final RedhawkScheduler.User PROFESSOR =
            new RedhawkScheduler.User(
                    PROFESSOR_NAME, "PROFESSOR", TIME_ZONE, 30);

    @BeforeEach
    void prepareAccounts() throws Exception {
        Database.initialize();
        try (Connection c = Database.getConnection();
             PreparedStatement customer = c.prepareStatement("""
                     INSERT OR IGNORE INTO customers (name, active, version)
                     VALUES (?, 1, '')
                     """);
             PreparedStatement removeEvents = c.prepareStatement(
                     "DELETE FROM events WHERE owner IN (?, ?)");
             PreparedStatement removeUsers = c.prepareStatement(
                     "DELETE FROM users WHERE username IN (?, ?)");
             PreparedStatement insertUser = c.prepareStatement("""
                     INSERT INTO users
                     (username, password_hash, role, customer, active, tz, remind)
                     VALUES (?, 'testhash', ?, ?, 1, ?, 30)
                     """)) {
            customer.setString(1, CUSTOMER);
            customer.executeUpdate();

            removeEvents.setString(1, STUDENT_NAME);
            removeEvents.setString(2, PROFESSOR_NAME);
            removeEvents.executeUpdate();

            removeUsers.setString(1, STUDENT_NAME);
            removeUsers.setString(2, PROFESSOR_NAME);
            removeUsers.executeUpdate();

            addUser(insertUser, STUDENT_NAME, "STUDENT");
            addUser(insertUser, PROFESSOR_NAME, "PROFESSOR");
        }
    }

    @AfterEach
    void removeAccounts() throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement events = c.prepareStatement(
                     "DELETE FROM events WHERE owner IN (?, ?)");
             PreparedStatement users = c.prepareStatement(
                     "DELETE FROM users WHERE username IN (?, ?)");
             PreparedStatement customer = c.prepareStatement("""
                     DELETE FROM customers WHERE name = ?
                     AND NOT EXISTS (SELECT 1 FROM users WHERE customer = ?)
                     """)) {
            events.setString(1, STUDENT_NAME);
            events.setString(2, PROFESSOR_NAME);
            events.executeUpdate();

            users.setString(1, STUDENT_NAME);
            users.setString(2, PROFESSOR_NAME);
            users.executeUpdate();

            customer.setString(1, CUSTOMER);
            customer.setString(2, CUSTOMER);
            customer.executeUpdate();
        }
    }

    @Test
    void UC1_studentCanCreateViewAndDeletePersonalEvent() throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            Map<String, String> event = event(
                    "Study session", EVENT_DATE, "09:00", "NONE", null);

            // Act
            Object saved = RedhawkScheduler.saveEvent(c, STUDENT, event, null);
            Map<?, ?> calendar = calendar(c, STUDENT, EVENT_DATE);
            int eventId = eventId(STUDENT_NAME, "Study session");
            RedhawkScheduler.deleteEvent(
                    c, STUDENT, Map.of("id", String.valueOf(eventId)));
            Map<?, ?> calendarAfterDelete =
                    calendar(c, STUDENT, EVENT_DATE);

            // Assert
            assertEquals(Map.of("ok", true), saved);
            assertTrue(hasEvent(calendar, "Study session", "PERSONAL"));
            assertFalse(hasEvent(
                    calendarAfterDelete, "Study session", "PERSONAL"));
        }
    }

    @Test
    void UC1_missingRequiredDetailsAreRejectedWithoutSaving()
            throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            Map<String, String> incomplete =
                    Map.of("title", "", "date", "", "time", "");

            // Act
            RedhawkScheduler.Http error = assertThrows(
                    RedhawkScheduler.Http.class,
                    () -> RedhawkScheduler.saveEvent(
                            c, STUDENT, incomplete, null));

            // Assert
            assertEquals(400, error.code);
            assertEquals(
                    "Enter a name, date, and time. Try again.",
                    error.getMessage());
            assertEquals(0, eventCount(STUDENT_NAME));
        }
    }

    @Test
    void UC1_studentCannotDeleteAnotherUsersEvent() throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            RedhawkScheduler.saveEvent(c, STUDENT,
                    event("Study session", EVENT_DATE, "09:00", "NONE", null),
                    null);
            int eventId = eventId(STUDENT_NAME, "Study session");

            // Act
            RedhawkScheduler.Http error = assertThrows(
                    RedhawkScheduler.Http.class,
                    () -> RedhawkScheduler.deleteEvent(
                            c, PROFESSOR,
                            Map.of("id", String.valueOf(eventId))));

            // Assert
            assertEquals(404, error.code);
            assertEquals(1, eventCount(STUDENT_NAME));
        }
    }

    @Test
    void UC2_professorCanScheduleClassForAStudent() throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            Map<String, String> classEvent = classEvent(
                    "Biology", EVENT_DATE, "10:00", "NONE", null,
                    STUDENT_NAME);

            // Act
            Object saved = RedhawkScheduler.saveEvent(
                    c, PROFESSOR, classEvent, null);
            Map<?, ?> studentCalendar =
                    calendar(c, STUDENT, EVENT_DATE);

            // Assert
            assertEquals(Map.of("ok", true), saved);
            assertTrue(hasEvent(studentCalendar, "Biology", "CLASS"));
            assertEquals(STUDENT_NAME,
                    storedAttendees(PROFESSOR_NAME, "Biology"));
        }
    }

    @Test
    void UC2_recurringClassOverlapWarnsBeforeSaveAndCanBeOverridden()
            throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            RedhawkScheduler.saveEvent(c, STUDENT,
                    event("Study session", EVENT_DATE, "10:00", "WEEKLY",
                            EVENT_DATE.plusWeeks(3)),
                    null);
            Map<String, String> classEvent = classEvent(
                    "Biology", EVENT_DATE, "10:00", "WEEKLY",
                    EVENT_DATE.plusWeeks(3), STUDENT_NAME);

            // Act
            Object warning = RedhawkScheduler.saveEvent(
                    c, PROFESSOR, classEvent, null);

            // Assert
            assertTrue(warning instanceof RedhawkScheduler.Reply);
            RedhawkScheduler.Reply reply =
                    (RedhawkScheduler.Reply) warning;
            assertEquals(409, reply.code());
            assertTrue(reply.body() instanceof Map<?, ?>);
            Map<?, ?> body = (Map<?, ?>) reply.body();
            assertEquals(
                    "This event overlaps with something already scheduled.",
                    body.get("error"));
            assertTrue(hasConflict(body, "Study session", STUDENT_NAME));
            assertEquals(0, eventCount(PROFESSOR_NAME));

            Map<String, String> saveAnyway = new HashMap<>(classEvent);
            saveAnyway.put("force", "1");
            Object saved = RedhawkScheduler.saveEvent(
                    c, PROFESSOR, saveAnyway, null);
            Map<?, ?> studentCalendar =
                    calendar(c, STUDENT, EVENT_DATE);
            List<?> occurrences =
                    (List<?>) studentCalendar.get("events");
            long recurringClassOccurrences = occurrences.stream()
                    .filter(item -> item instanceof Map<?, ?> row
                            && "Biology".equals(row.get("title"))
                            && "CLASS".equals(row.get("kind")))
                    .count();

            // Assert
            assertEquals(Map.of("ok", true), saved);
            assertEquals(4, recurringClassOccurrences);
        }
    }

    @Test
    void UC2_classRequiresAtLeastOneStudentAttendee() throws Exception {
        // Arrange
        try (Connection c = Database.getConnection()) {
            Map<String, String> classEvent = classEvent(
                    "Biology", EVENT_DATE, "10:00", "NONE", null, "");

            // Act
            RedhawkScheduler.Http error = assertThrows(
                    RedhawkScheduler.Http.class,
                    () -> RedhawkScheduler.saveEvent(
                            c, PROFESSOR, classEvent, null));

            // Assert
            assertEquals(400, error.code);
            assertEquals("Add at least one student username.",
                    error.getMessage());
            assertEquals(0, eventCount(PROFESSOR_NAME));
        }
    }

    private static void addUser(
            PreparedStatement statement, String username, String role)
            throws Exception {
        statement.setString(1, username);
        statement.setString(2, role);
        statement.setString(3, CUSTOMER);
        statement.setString(4, TIME_ZONE);
        statement.executeUpdate();
    }

    private static Map<String, String> event(
            String title,
            LocalDate date,
            String time,
            String repeat,
            LocalDate until) {
        return Map.of(
                "title", title,
                "date", date.toString(),
                "time", time,
                "minutes", "60",
                "repeat", repeat,
                "until", until == null ? "" : until.toString());
    }

    private static Map<String, String> classEvent(
            String title,
            LocalDate date,
            String time,
            String repeat,
            LocalDate until,
            String attendees) {
        Map<String, String> values =
                new HashMap<>(event(title, date, time, repeat, until));
        values.put("type", "CLASS");
        values.put("attendees", attendees);
        return values;
    }

    private static Map<?, ?> calendar(
            Connection c,
            RedhawkScheduler.User user,
            LocalDate from) throws Exception {
        return (Map<?, ?>) RedhawkScheduler.listEvents(c, user,
                Map.of("from", from.toString(),
                        "to", from.plusDays(31).toString()));
    }

    private static boolean hasEvent(
            Map<?, ?> calendar, String title, String kind) {
        List<?> events = (List<?>) calendar.get("events");
        return events.stream().anyMatch(item -> item instanceof Map<?, ?> row
                && title.equals(row.get("title"))
                && kind.equals(row.get("kind")));
    }

    private static boolean hasConflict(
            Map<?, ?> response, String title, String student) {
        List<?> conflicts = (List<?>) response.get("conflicts");
        return conflicts.stream().anyMatch(item ->
                item instanceof Map<?, ?> row
                        && title.equals(row.get("title"))
                        && student.equals(row.get("student")));
    }

    private static int eventId(String owner, String title) throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement statement = c.prepareStatement("""
                     SELECT id FROM events WHERE owner = ? AND title = ?
                     """)) {
            statement.setString(1, owner);
            statement.setString(2, title);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static int eventCount(String owner) throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement statement = c.prepareStatement(
                     "SELECT COUNT(*) FROM events WHERE owner = ?")) {
            statement.setString(1, owner);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static String storedAttendees(String owner, String title)
            throws Exception {
        try (Connection c = Database.getConnection();
             PreparedStatement statement = c.prepareStatement("""
                     SELECT attendees FROM events
                     WHERE owner = ? AND title = ?
                     """)) {
            statement.setString(1, owner);
            statement.setString(2, title);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }
}
