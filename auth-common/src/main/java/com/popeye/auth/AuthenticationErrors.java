package com.popeye.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

final class AuthenticationErrors {
    private static final JsonMapper JSON = new JsonMapper();

    private AuthenticationErrors() {}

    static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        write(response, 401, "UNAUTHORIZED", "로그인이 필요하거나 인증 정보가 유효하지 않습니다.");
    }

    static void forbidden(HttpServletResponse response) throws IOException {
        write(response, 403, "FORBIDDEN", "접근 권한이 없습니다.");
    }

    private static void write(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        JSON.writeValue(response.getWriter(), Map.of("code", code, "message", message, "fieldErrors", List.of()));
    }
}
