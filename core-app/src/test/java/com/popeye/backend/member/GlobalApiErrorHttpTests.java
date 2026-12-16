package com.popeye.backend.member;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import com.popeye.backend.popup.service.PopupListService;
import com.popeye.web.ApiController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.autoconfigure.exclude=" + LoginContractSupport.EXCLUDED_DATABASE,
                "spring.web.error.include-message=always", "spring.web.error.include-stacktrace=always"})
@Import(GlobalApiErrorHttpTests.BindingProbe.class)
class GlobalApiErrorHttpTests extends LoginContractSupport {
    private static final String INTERNAL_DETAIL = "test-only internal diagnostic";
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private AccessTokenIssuer issuer;

    @MockitoBean
    private JdbcClient jdbc;

    @MockitoBean
    private PopupListService popups;

    @MockitoBean
    private SignupService signup;

    @Test
    void identifiesTheMissingRequestParameterInTheCommon400Response() throws Exception {
        // When
        var response = send(get("/api/popups/test-error-binding"));

        // Then
        var body = assertError(response, 400, "VALIDATION_FAILED");
        var fields = body.get("fieldErrors");
        assertThat(fields.size()).isEqualTo(1);
        assertThat(fields.get(0).get("field").asString()).isEqualTo("count");
        assertThat(fields.get(0).get("reason").asString()).isNotBlank();
    }

    @Test
    void returnsTheCommon415ResponseForAnUnsupportedSignupContentType() throws Exception {
        // Given
        var request = post("/api/auth/signup", "text/plain", "test-only invalid body");

        // When
        var response = send(request);

        // Then
        var body = assertError(response, 415, "UNSUPPORTED_MEDIA_TYPE");
        assertThat(body.get("fieldErrors").isEmpty()).isTrue();
        assertThat(response.headers().allValues(HttpHeaders.ACCEPT))
                .anyMatch(mediaTypes -> mediaTypes.contains("application/json"));
        verifyNoInteractions(signup);
    }

    @Test
    void returns415BeforeControllerSelectionAndKeepsAuthenticationFirst() throws Exception {
        // Given
        var request = request("/api/host/popups").header(HttpHeaders.CONTENT_TYPE, "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("test-only invalid body"));

        // When
        var unauthenticated = send(request.build());
        var authenticated = send(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + issuer.issue(42)).build());

        // Then
        assertError(unauthenticated, 401, "UNAUTHORIZED");
        assertThat(unauthenticated.headers().firstValue(HttpHeaders.WWW_AUTHENTICATE)).contains("Bearer");
        assertThat(assertError(authenticated, 415, "UNSUPPORTED_MEDIA_TYPE").get("fieldErrors").isEmpty()).isTrue();
        assertThat(authenticated.headers().allValues(HttpHeaders.ACCEPT)).contains("application/json");
    }

    @Test
    void returnsOnlyTheCommon500ResponseEvenWhenBootErrorDetailsAreEnabled() throws Exception {
        // Given
        given(popups.findPage(anyInt(), anyInt())).willThrow(new IllegalStateException(INTERNAL_DETAIL));

        // When
        var response = send(request("/api/popups").setHeader(HttpHeaders.ACCEPT, "text/html, application/json;q=0.8")
                .GET().build());

        // Then
        var body = assertError(response, 500, "INTERNAL_ERROR");
        assertThat(body.get("fieldErrors").isEmpty()).isTrue();
        assertThat(response.body()).doesNotContain(INTERNAL_DETAIL, "IllegalStateException");
    }

    @Test
    void preservesTheExistingPopupPaginationError() throws Exception {
        // When
        var response = send(get("/api/popups?page=abc"));

        // Then
        var body = assertError(response, 400, "VALIDATION_FAILED");
        assertThat(body.get("fieldErrors").get(0).get("field").asString()).isEqualTo("page");
        assertThat(body.get("message").asString()).isEqualTo("페이지 조회 조건을 확인해 주세요.");
        verifyNoInteractions(popups);
    }

    @Test
    void preservesTheExistingSignupConflict() throws Exception {
        // Given
        given(signup.signup(any())).willThrow(new SignupService.DuplicateEmailException());

        // When
        var response = send(post("/api/auth/signup", "application/json", "{}"));

        // Then
        var body = assertError(response, 409, "EMAIL_DUPLICATED");
        assertThat(body.get("fieldErrors").isEmpty()).isTrue();
    }

    @Test
    void publishesTheCommonErrorSchemaForSignupAndThePopupList() throws Exception {
        // When
        var auth = send(get("/v3/api-docs/auth"));
        var popup = send(get("/v3/api-docs/popup"));

        // Then
        assertThat(auth.statusCode()).isEqualTo(200);
        assertThat(popup.statusCode()).isEqualTo(200);
        var signupResponses = JSON.readTree(auth.body()).at("/paths/~1api~1auth~1signup/post/responses");
        var popupResponses = JSON.readTree(popup.body()).at("/paths/~1api~1popups/get/responses");
        String schemaPath = "/content/application~1json/schema/$ref";
        assertThat(signupResponses.at("/415" + schemaPath).asString()).isEqualTo("#/components/schemas/ApiErrorResponse");
        assertThat(signupResponses.at("/500" + schemaPath).asString()).isEqualTo("#/components/schemas/ApiErrorResponse");
        assertThat(popupResponses.at("/500" + schemaPath).asString()).isEqualTo("#/components/schemas/ApiErrorResponse");
    }

    private HttpRequest get(String path) {
        return request(path).GET().build();
    }

    private HttpRequest post(String path, String mediaType, String body) {
        return request(path).header(HttpHeaders.CONTENT_TYPE, mediaType)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header(HttpHeaders.ACCEPT, "application/json");
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .startsWith("application/json");
        var body = JSON.readTree(response.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("code", "message", "fieldErrors");
        assertThat(body.get("code").asString()).isEqualTo(code);
        assertThat(body.get("message").asString()).isNotBlank();
        assertThat(body.get("fieldErrors").isArray()).isTrue();
        assertThat(response.headers().firstValue(HttpHeaders.CACHE_CONTROL).orElse("")).contains("no-store");
        return body;
    }

    @TestComponent
    @ApiController
    static class BindingProbe {
        @GetMapping("/popups/test-error-binding")
        int count(@RequestParam("count") int count) {
            return count;
        }
    }
}
