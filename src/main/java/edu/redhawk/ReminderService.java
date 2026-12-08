package edu.redhawk;

public final class ReminderService {

    public static final int MAX_MINUTES = 10_080;
    public static final String RANGE_ERROR =
            "Reminder time must be between 0 minutes and 7 days.";

    private ReminderService() {
    }

    public static int validate(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(RANGE_ERROR);
        }

        final String trimmed = value.trim();
        if (!trimmed.matches("\\d+")) {
            throw new IllegalArgumentException(
                    "Reminder time must be an integer between 0 minutes and 7 days.");
        }

        try {
            int reminder = Integer.parseInt(trimmed);
            if (reminder < 0 || reminder > MAX_MINUTES) {
                throw new IllegalArgumentException(RANGE_ERROR);
            }
            return reminder;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(RANGE_ERROR);
        }
    }
}
