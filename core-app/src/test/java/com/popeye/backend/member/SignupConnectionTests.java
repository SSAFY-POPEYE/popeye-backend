package com.popeye.backend.member;

import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class SignupConnectionTests {
    private static final String EMAIL = "api01-review@example.test";
    @Autowired SignupService service;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @MockitoBean PasswordHash passwordHash;

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM users WHERE email = ?").param(EMAIL).update();
    }

    @Test
    void hashesWithoutAnActiveTransactionOrBoundDatabaseConnectionThenPersistsMember() {
        // Given
        when(passwordHash.encode("Example!123")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertFalse(TransactionSynchronizationManager.hasResource(dataSource));
            return "test-password-hash";
        });
        var request = new SignupRequest(EMAIL, "Example!123", "리뷰회원", "2000-01-01",
                "UNDISCLOSED", "01012345678");
        // When
        long memberId = service.signup(request);
        // Then
        assertTrue(memberId > 0);
        assertEquals("test-password-hash", jdbc.sql("SELECT password_hash FROM users WHERE id = ?")
                .param(memberId).query(String.class).single());
        verify(passwordHash).encode("Example!123");
    }
}
