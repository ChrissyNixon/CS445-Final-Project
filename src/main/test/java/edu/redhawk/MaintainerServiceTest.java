
package edu.redhawk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaintainerServiceTest {

    @Test
    void TC05_emptyCustomerNameIsRejected() {

        // Arrange
        MaintainerService service = new MaintainerService();

        // Act and Assert
        assertThrows(
            IllegalArgumentException.class,
            () -> service.setCustomerAccess("", false)
        );
    }

    @Test
    void TC06_systemCustomerAccessCannotBeChanged() {

        // Arrange
        MaintainerService service = new MaintainerService();

        // Act and Assert
        assertThrows(
            IllegalArgumentException.class,
            () -> service.setCustomerAccess("SYSTEM", false)
        );
    }

    @Test
    void TC06_systemCustomerAccessIsCaseInsensitive() {

        // Arrange
        MaintainerService service = new MaintainerService();

        // Act and Assert
        assertThrows(
            IllegalArgumentException.class,
            () -> service.setCustomerAccess("system", false)
        );
    }
}
