package com.popeye.backend.common;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "공통")
class ServerTimeController {

    private static final DateTimeFormatter SERVER_TIME_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT)
                    .withZone(ZoneId.of("Asia/Seoul"));

    private final Clock clock;

    ServerTimeController(@Qualifier("applicationClock") Clock clock) {
        this.clock = clock;
    }

    @GetMapping(value = "/server-time", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getServerTime", summary = "API-05 서버 시각 조회",
            description = "인증 없이 현재 서버 시각을 서울 오프셋의 ISO 8601 문자열로 밀리초까지 반환합니다.")
    @ApiResponse(responseCode = "200", description = "서버 시각 조회 성공",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL,
                    schema = @Schema(type = "string", example = "no-store")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ServerTimeResponse.class),
                    examples = @ExampleObject(name = "serverTime", value = """
                            {"code":"SERVER_TIME","data":{"serverTime":"2026-12-20T13:59:50.000+09:00"}}
                            """)))
    ResponseEntity<ServerTimeResponse> getServerTime() {
        String serverTime = SERVER_TIME_FORMAT.format(clock.instant());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ServerTimeResponse("SERVER_TIME", new ServerTimeData(serverTime)));
    }

    record ServerTimeResponse(String code, ServerTimeData data) {}

    record ServerTimeData(
            @Schema(format = "date-time", example = "2026-12-20T13:59:50.000+09:00") String serverTime) {}
}
