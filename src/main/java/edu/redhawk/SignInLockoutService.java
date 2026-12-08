package edu.redhawk;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class SignInLockoutService {

    static final int MAX_FAILED_ATTEMPTS = 5;
    static final Duration LOCKOUT_DURATION = Duration.ofMinutes(1);

    private final Clock clock;
    private final Map<String, AccountFailures> failures = new HashMap<>();

    SignInLockoutService() {
        this(Clock.systemUTC());
    }

    SignInLockoutService(Clock clock) {
        this.clock = clock;
    }

    synchronized boolean isLocked(String username) {
        String key = key(username);
        AccountFailures state = failures.get(key);
        if (state == null || state.lockedUntil == null) {
            return false;
        }
        if (clock.instant().isBefore(state.lockedUntil)) {
            return true;
        }
        failures.remove(key);
        return false;
    }

    synchronized void recordFailure(String username) {
        String key = key(username);
        AccountFailures state = failures.computeIfAbsent(
                key, ignored -> new AccountFailures());
        Instant now = clock.instant();
        if (state.lockedUntil != null) {
            if (now.isBefore(state.lockedUntil)) {
                return;
            }
            state.failedAttempts = 0;
            state.lockedUntil = null;
        }
        state.failedAttempts++;
        if (state.failedAttempts >= MAX_FAILED_ATTEMPTS) {
            state.failedAttempts = 0;
            state.lockedUntil = now.plus(LOCKOUT_DURATION);
        }
    }

    synchronized void recordSuccess(String username) {
        String key = key(username);
        AccountFailures state = failures.get(key);
        if (state == null) {
            return;
        }
        if (state.lockedUntil == null
                || !clock.instant().isBefore(state.lockedUntil)) {
            failures.remove(key);
        }
    }

    private static String key(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private static final class AccountFailures {
        private int failedAttempts;
        private Instant lockedUntil;
    }
}
