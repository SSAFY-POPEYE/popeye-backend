package com.popeye.backend.member;

import java.sql.ResultSet;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginPasswordHashWorkflowTests {
    @Test
    void unknownAccountUsesOneReusableBcryptCost10DummyAndNeverIssuesToken() {
        // Given
        JdbcClient jdbc = queryReturning(null);
        var passwords = spy(new PasswordHash());
        var tokens = mock(AccessTokenIssuer.class);
        var service = new LoginService(jdbc, passwords, tokens);
        // When
        for (int i = 0; i < 2; i++) assertThrows(LoginService.LoginFailedException.class,
                () -> service.login(new LoginRequest("missing@example.test", "Example!123")));
        // Then
        var stored = ArgumentCaptor.forClass(String.class);
        verify(passwords, times(2)).matches(eq("Example!123"), stored.capture());
        assertEquals(stored.getAllValues().get(0), stored.getAllValues().get(1));
        assertTrue(stored.getValue().matches("\\$2b\\$10\\$[./A-Za-z0-9]{53}"));
        verify(passwords, times(1)).encode(anyString());
        verifyNoInteractions(tokens);
    }

    @Test
    void authenticatesIndependentBcryptAccountAndIssuesTokenWithoutRewritingHash() {
        // Given
        String hash = BcryptTestPasswords.encode("Example!123");
        JdbcClient jdbc = queryReturning(hash);
        var tokens = mock(AccessTokenIssuer.class);
        when(tokens.issue(42L)).thenReturn("issued-token");
        var service = new LoginService(jdbc, new PasswordHash(), tokens);
        // When
        var response = service.login(new LoginRequest("member@example.test", "Example!123"));
        // Then
        assertEquals(42L, response.member().memberId());
        assertEquals("Member", response.member().name());
        assertEquals("issued-token", response.accessToken());
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(1)).sql(sql.capture());
        assertTrue(sql.getValue().stripLeading().startsWith("SELECT"));
        verify(tokens).issue(42L);
    }

    @Test
    void rejectsIncorrectBcryptPasswordWithoutIssuingToken() {
        // Given
        JdbcClient jdbc = queryReturning(BcryptTestPasswords.encode("Example!123"));
        var tokens = mock(AccessTokenIssuer.class);
        var service = new LoginService(jdbc, new PasswordHash(), tokens);
        // When / Then
        assertThrows(LoginService.LoginFailedException.class,
                () -> service.login(new LoginRequest("member@example.test", "Wrong!123")));
        verifyNoInteractions(tokens);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static JdbcClient queryReturning(String hash) {
        JdbcClient jdbc = mock(JdbcClient.class);
        var statement = mock(JdbcClient.StatementSpec.class);
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), any())).thenReturn(statement);
        doAnswer(invocation -> {
            var result = mock(JdbcClient.MappedQuerySpec.class);
            Object member = null;
            if (hash != null) {
                var row = mock(ResultSet.class);
                when(row.getLong("id")).thenReturn(42L);
                when(row.getString("password_hash")).thenReturn(hash);
                when(row.getString("name")).thenReturn("Member");
                RowMapper mapper = invocation.getArgument(0);
                member = mapper.mapRow(row, 0);
            }
            when(result.optional()).thenReturn(Optional.ofNullable(member));
            return result;
        }).when(statement).query(any(RowMapper.class));
        return jdbc;
    }
}
