
package edu.redhawk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PasswordUtilTest {

    @Test
    void TC09_validPasswordCanBeHashed() throws Exception {

        // Arrange
        String password = "Pass123!";

        // Act
        String hashedPassword = PasswordUtil.hash(password);

        // Assert
        assertNotEquals(password, hashedPassword);
        assertNotNull(hashedPassword);
    }

    @Test
    void TC09_correctPasswordPassesVerification() throws Exception {

        // Arrange
        String password = "Pass123!";
        String hashedPassword = PasswordUtil.hash(password);

        // Act
        boolean result = PasswordUtil.verify(password, hashedPassword);

        // Assert
        assertTrue(result);
    }

    @Test
    void TC09_incorrectPasswordFailsVerification() throws Exception {

        // Arrange
        String hashedPassword = PasswordUtil.hash("Pass123!");

        // Act
        boolean result = PasswordUtil.verify("Wrong123!", hashedPassword);

        // Assert
        assertFalse(result);
    }

    @ParameterizedTest
    @ValueSource(ints = {7, 8, 9})
    void passwordLengthBoundaryTest(int length) throws Exception {

        // Arrange
        String password = "A".repeat(length);

        // Act and Assert
        if (length < 8) {
            assertThrows(
                IllegalArgumentException.class,
                () -> PasswordUtil.hash(password)
            );
        } else {
            assertDoesNotThrow(() -> PasswordUtil.hash(password));
        }
    }
}
