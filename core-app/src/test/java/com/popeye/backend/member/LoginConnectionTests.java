package com.popeye.backend.member;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginConnectionTests {
    @Test
    void returnsJdbcConnectionBeforePasswordVerification() throws Exception {
        // Given: execute the real JdbcClient query and resource cleanup against a controlled JDBC driver.
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rows = mock(ResultSet.class);
        var closed = new AtomicBoolean();
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, false);
        when(rows.getLong("id")).thenReturn(42L);
        when(rows.getString("name")).thenReturn("Member");
        when(rows.getString("password_hash")).thenReturn("stored-hash");
        doAnswer(invocation -> { closed.set(true); return null; }).when(connection).close();
        var passwords = mock(PasswordHash.class);
        var tokens = mock(AccessTokenIssuer.class);
        when(passwords.encode(anyString())).thenReturn("dummy-hash");
        when(passwords.matches("Example!123", "stored-hash")).thenAnswer(invocation -> {
            assertTrue(closed.get(), "Password derivation must not occupy a JDBC connection");
            return true;
        });
        when(tokens.issue(42L)).thenReturn("token");
        var service = new LoginService(JdbcClient.create(dataSource), passwords, tokens);
        // When
        var response = service.login(new LoginRequest("member@example.test", "Example!123"));
        // Then
        assertEquals(42L, response.member().memberId());
        verify(connection).close();
        verify(passwords).matches("Example!123", "stored-hash");
    }
}
