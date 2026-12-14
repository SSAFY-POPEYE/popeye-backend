package com.popeye.backend.member;

import java.util.UUID;
import javax.sql.DataSource;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

/** Must run on a dedicated test database, without an enclosing test transaction. */
@SpringBootTest
class LoginDatabaseConnectionTests extends LoginContractSupport {
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @Autowired LoginService service;
    @MockitoSpyBean PasswordHash passwords;

    @Test
    void actualPoolHasNoBorrowedConnectionDuringPasswordVerification() throws Exception {
        // Given
        String email = "api02-pool-" + UUID.randomUUID() + "@example.test";
        String stored = BcryptTestPasswords.encode("Example!123");
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone)
                VALUES (?, ?, 'Pool Test', '2000-01-01', 'UNDISCLOSED', '01012345678')
                """).param(email).param(stored).update();
        try {
            var pool = dataSource.unwrap(HikariDataSource.class);
            doAnswer(invocation -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertFalse(TransactionSynchronizationManager.hasResource(dataSource));
                assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections());
                return invocation.callRealMethod();
            }).when(passwords).matches(eq("Example!123"), eq(stored));
            // When
            var response = service.login(new LoginRequest(email, "Example!123"));
            // Then
            assertEquals("Pool Test", response.member().name());
        } finally {
            jdbc.sql("DELETE FROM users WHERE email = ?").param(email).update();
        }
    }
}
