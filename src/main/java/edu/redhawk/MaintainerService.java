
package edu.redhawk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MaintainerService {

    public MaintainerService() {
        // Uses the shared Database utility class.
    }

    // Get all customers.
    public List<Map<String, Object>> getCustomers()
            throws SQLException {

        List<Map<String, Object>> customers = new ArrayList<>();

        String sql = """
                SELECT name, active, version
                FROM customers
                ORDER BY name
                """;

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {

                Map<String, Object> customer = new LinkedHashMap<>();

                customer.put("name", rs.getString("name"));
                customer.put("active", rs.getInt("active") == 1);
                customer.put("version", rs.getString("version"));

                customers.add(customer);
            }
        }

        return customers;
    }

    // Create a customer.
    public boolean createCustomer(String name)
            throws SQLException {

        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "Customer name is required."
            );
        }

        String sql = """
                INSERT INTO customers (name, active, version)
                VALUES (?, 1, '')
                """;

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {

            stmt.setString(1, name.trim());

            return stmt.executeUpdate() == 1;
        }
    }

    // Revoke or restore customer access.
    public boolean setCustomerAccess(
            String customerName,
            boolean active) throws SQLException {

        if (customerName == null || customerName.isBlank()) {
            throw new IllegalArgumentException(
                    "Customer name is required."
            );
        }

        if ("SYSTEM".equalsIgnoreCase(customerName.trim())) {
            throw new IllegalArgumentException(
                    "SYSTEM customer access cannot be changed."
            );
        }

        String sql = """
                UPDATE customers
                SET active = ?
                WHERE name = ?
                """;

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {

            stmt.setInt(1, active ? 1 : 0);
            stmt.setString(2, customerName.trim());

            return stmt.executeUpdate() == 1;
        }
    }

    // Update a customer's application version.
    public boolean updateCustomerVersion(
            String customerName,
            String version) throws SQLException {

        if (customerName == null || customerName.isBlank()
                || version == null || version.isBlank()) {

            throw new IllegalArgumentException(
                    "Customer and version are required."
            );
        }

        String sql = """
                UPDATE customers
                SET version = ?
                WHERE name = ?
                """;

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {

            stmt.setString(1, version.trim());
            stmt.setString(2, customerName.trim());

            return stmt.executeUpdate() == 1;
        }
    }

    // Get the total number of customers.
    public int getCustomerCount() throws SQLException {

        String sql = "SELECT COUNT(*) FROM customers";

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {

            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    // Get the number of active customers.
    public int getActiveCustomerCount() throws SQLException {

        String sql = """
                SELECT COUNT(*)
                FROM customers
                WHERE active = 1
                """;

        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {

            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
