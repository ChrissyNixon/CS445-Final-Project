package edu.redhawk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class ReminderServiceTest {

    @Test
    void AC_R1_customReminder30IsAccepted() {
        assertEquals(30, ReminderService.validate("30"));
    }

    @Test
    void AC_R2_negativeReminderIsRejectedWithoutChangingValues() {
        assertThrows(IllegalArgumentException.class,
                () -> ReminderService.validate("-1"));
    }

    @Test
    void AC_R3_longestReminderIsAccepted() {
        assertEquals(10080, ReminderService.validate("10080"));
    }

    @Test
    void AC_R3_reminderAboveLongestIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ReminderService.validate("10081"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "5", "15", "30", "60", "1440"})
    void AC_R4_presetReminderIsAccepted(String preset) {
        assertEquals(Integer.parseInt(preset),
                ReminderService.validate(preset));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.5", "text", "", " "})
    void AC_R5_fractionalOrTextReminderIsRejected(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> ReminderService.validate(value));
    }
}
