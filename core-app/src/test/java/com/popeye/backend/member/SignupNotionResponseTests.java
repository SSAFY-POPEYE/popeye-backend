package com.popeye.backend.member;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** API-01, Refs #57. Verify the controller's response contract independently of route migration. */
class SignupNotionResponseTests {
    private final SignupService service = mock(SignupService.class);
    private final SignupController controller = new SignupController(service);
    private final JsonMapper json = new JsonMapper();

    @Test
    void successContainsOnlyCodeAndStringMemberIdIncludingLargeIds() {
        // Given
        when(service.signup(any())).thenReturn(9007199254740993L);
        var request = new SignupRequest("api01-response@example.test", "Example!123", "Member", "2000-01-01",
                "UNDISCLOSED", "01012345678");
        // When
        var response = controller.signup(request);
        var body = json.readTree(json.writeValueAsString(response.getBody()));
        // Then
        assertEquals(201, response.getStatusCode().value());
        assertEquals("SIGNUP_COMPLETED", body.path("code").asString());
        assertEquals(2, body.size());
        assertEquals(1, body.path("data").size());
        assertTrue(body.path("data").path("memberId").isString());
        assertEquals("9007199254740993", body.path("data").path("memberId").asString());
        verify(service).signup(request);
    }

    @Test
    void successAndBothApplicationErrorsAreNeverCached() {
        // Given
        when(service.signup(any())).thenReturn(1L);
        var invalid = new SignupValidation.InvalidSignupException(
                List.of(new SignupValidation.FieldError("name", "Name is required")));
        // When / Then
        assertEquals("no-store", controller.signup(new SignupRequest("api01-response@example.test", "Example!123",
                "Member", "2000-01-01", "UNDISCLOSED", "01012345678")).getHeaders().getCacheControl());
        assertEquals("no-store", controller.invalidInput(invalid).getHeaders().getCacheControl());
        assertEquals("no-store", controller.duplicateEmail(new SignupService.DuplicateEmailException())
                .getHeaders().getCacheControl());
    }
}
