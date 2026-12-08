package edu.redhawk;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SignInLockoutAcceptanceTest {

    private static final String CUSTOMER = "LOCKOUT_TEST_CUSTOMER";
    private static final String USERNAME = "lockout_test_user";
    private static final String PASSWORD = "LockoutPass123";

    @BeforeEach
    void prepareAccount() throws Exception {
        Database.initialize();
        try (var c = Database.getConnection();
             var customer = c.prepareStatement("""
                     INSERT OR REPLACE INTO customers (name, active, version)
                     VALUES (?, 1, '')
                     """);
             var user = c.prepareStatement("""
                     INSERT OR REPLACE INTO users
                     (username, password_hash, role, customer, active)
                     VALUES (?, ?, 'STUDENT', ?, 1)
                     """)) {
            customer.setString(1, CUSTOMER);
            customer.executeUpdate();
            user.setString(1, USERNAME);
            user.setString(2, PasswordUtil.hash(PASSWORD));
            user.setString(3, CUSTOMER);
            user.executeUpdate();
        }
    }

    @AfterEach
    void removeAccount() throws Exception {
        RedhawkScheduler.SESSIONS.entrySet()
                .removeIf(entry -> USERNAME.equals(entry.getValue()));
        try (var c = Database.getConnection();
             var logs = c.prepareStatement(
                     "DELETE FROM sessions_log WHERE username = ?");
             var user = c.prepareStatement(
                     "DELETE FROM users WHERE username = ?");
             var customer = c.prepareStatement(
                     "DELETE FROM customers WHERE name = ?")) {
            logs.setString(1, USERNAME);
            logs.executeUpdate();
            user.setString(1, USERNAME);
            user.executeUpdate();
            customer.setString(1, CUSTOMER);
            customer.executeUpdate();
        }
    }

    @Test
    void AC_L1_fiveFailuresLockTheNextAttemptImmediately() throws Exception {
        // Arrange
        MutableClock clock = new MutableClock();
        SignInLockoutService lockouts = new SignInLockoutService(clock);
        try (var c = Database.getConnection()) {
            for (int attempt = 0; attempt < 5; attempt++) {
                assertLoginError(c, lockouts, USERNAME, "bad", 401);
            }

            // Act
            RedhawkScheduler.Http error = assertLoginError(
                    c, lockouts, USERNAME, "bad", 429);

            // Assert
            assertEquals("Too many failed sign-ins. Wait a minute...",
                    error.getMessage());
        }
    }

    @Test
    void AC_L2_correctPasswordIsRefusedDuringLockout() throws Exception {
        // Arrange
        MutableClock clock = new MutableClock();
        SignInLockoutService lockouts = new SignInLockoutService(clock);
        try (var c = Database.getConnection()) {
            lockAccount(c, lockouts);

            // Act
            RedhawkScheduler.Http error = assertLoginError(
                    c, lockouts, USERNAME, PASSWORD, 429);

            // Assert
            assertEquals("Too many failed sign-ins. Wait a minute...",
                    error.getMessage());
        }
    }

    @Test
    void AC_L3_correctPasswordWorksAfterOneMinuteAndResetsFailures()
            throws Exception {
        // Arrange
        MutableClock clock = new MutableClock();
        SignInLockoutService lockouts = new SignInLockoutService(clock);
        try (var c = Database.getConnection()) {
            lockAccount(c, lockouts);
            clock.advanceOneMinute();

            // Act
            Object result = RedhawkScheduler.login(
                    exchange(), c, credentials(USERNAME, PASSWORD), lockouts);

            // Assert
            assertTrue(result instanceof Map<?, ?>);
            assertFalse(lockouts.isLocked(USERNAME));
            assertLoginError(c, lockouts, USERNAME, "bad", 401);
        }
    }

    @Test
    void AC_L4_correctPasswordAfterFourFailuresResetsFailureCount()
            throws Exception {
        // Arrange
        MutableClock clock = new MutableClock();
        SignInLockoutService lockouts = new SignInLockoutService(clock);
        try (var c = Database.getConnection()) {
            for (int attempt = 0; attempt < 4; attempt++) {
                assertLoginError(c, lockouts, USERNAME, "bad", 401);
            }

            // Act
            Object result = RedhawkScheduler.login(
                    exchange(), c, credentials(USERNAME, PASSWORD), lockouts);

            // Assert
            assertTrue(result instanceof Map<?, ?>);
            assertFalse(lockouts.isLocked(USERNAME));
            assertLoginError(c, lockouts, USERNAME, "bad", 401);
        }
    }

    @Test
    void AC_L5_missingUsernameUsesSameErrorAndIsTracked() throws Exception {
        // Arrange
        MutableClock clock = new MutableClock();
        SignInLockoutService lockouts = new SignInLockoutService(clock);
        try (var c = Database.getConnection()) {
            RedhawkScheduler.Http existingError = assertLoginError(
                    c, lockouts, USERNAME, "bad", 401);

            // Act
            RedhawkScheduler.Http missingError = assertLoginError(
                    c, lockouts, "missing_lockout_user", "bad", 401);
            for (int attempt = 1; attempt < 5; attempt++) {
                assertLoginError(c, lockouts, "missing_lockout_user",
                        "bad", 401);
            }

            // Assert
            assertEquals(existingError.getMessage(), missingError.getMessage());
            assertTrue(lockouts.isLocked("missing_lockout_user"));
            assertLoginError(c, lockouts, "missing_lockout_user",
                    PASSWORD, 429);
        }
    }

    @Test
    void concurrentSuccessfulSignInsAreLoggedWithoutDatabaseErrors()
            throws Exception {
        // Arrange
        int attempts = 8;
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(attempts);
        SignInLockoutService lockouts =
                new SignInLockoutService(new MutableClock());
        var futures = new ArrayList<Future<Object>>();

        try {
            for (int attempt = 0; attempt < attempts; attempt++) {
                HttpExchange request = exchange();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Concurrent sign-in test did not start.");
                    }
                    try (var c = Database.getConnection()) {
                        return RedhawkScheduler.login(
                                request, c,
                                credentials(USERNAME, PASSWORD), lockouts);
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));

            // Act
            start.countDown();

            // Assert
            for (Future<Object> future : futures) {
                assertTrue(future.get(10, TimeUnit.SECONDS)
                        instanceof Map<?, ?>);
            }
            assertEquals(attempts, loginHistoryCount());
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static void lockAccount(
            java.sql.Connection c, SignInLockoutService lockouts)
            throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            assertLoginError(c, lockouts, USERNAME, "bad", 401);
        }
    }

    private static RedhawkScheduler.Http assertLoginError(
            java.sql.Connection c,
            SignInLockoutService lockouts,
            String username,
            String password,
            int expectedCode) {
        RedhawkScheduler.Http error = assertThrows(
                RedhawkScheduler.Http.class,
                () -> RedhawkScheduler.login(
                        exchange(), c, credentials(username, password),
                        lockouts));
        assertEquals(expectedCode, error.code);
        return error;
    }

    private static Map<String, String> credentials(
            String username, String password) {
        return Map.of("username", username, "password", password);
    }

    private static int loginHistoryCount() throws Exception {
        try (var c = Database.getConnection();
             var statement = c.prepareStatement("""
                     SELECT COUNT(*) FROM sessions_log
                     WHERE username = ? AND action = 'LOGIN'
                     """)) {
            statement.setString(1, USERNAME);
            try (var rs = statement.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static HttpExchange exchange() {
        HttpExchange exchange = mock(HttpExchange.class);
        when(exchange.getResponseHeaders()).thenReturn(new Headers());
        return exchange;
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-01-01T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            MutableClock copy = new MutableClock();
            copy.instant = instant;
            return copy;
        }

        @Override
        public Instant instant() {
            return instant;
        }

        private void advanceOneMinute() {
            instant = instant.plusSeconds(60);
        }
    }
}
