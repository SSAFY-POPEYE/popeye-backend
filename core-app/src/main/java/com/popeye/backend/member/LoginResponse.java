package com.popeye.backend.member;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "LoginResponse", description = "로그인 성공 응답")
record LoginResponse(@Schema(example = "LOGIN_COMPLETED") String code, Data data) {

    static LoginResponse from(LoginService.LoginResult result) {
        var member = result.member();
        return new LoginResponse("LOGIN_COMPLETED", new Data(result.accessToken(), "Bearer", result.expiresInSeconds(),
                new Member(Long.toString(member.memberId()), member.name(), member.role())));
    }

    @Override
    public String toString() { return "LoginResponse[redacted]"; }

    @Schema(name = "LoginData")
    record Data(
            @Schema(description = "다른 API의 Authorization 헤더에 사용할 RS256 JWT") String accessToken,
            @Schema(example = "Bearer", allowableValues = "Bearer") String tokenType,
            @Schema(description = "외부 설정의 초 단위 유효기간. JWT exp-iat와 같으며 운영값에는 기본값이 없습니다.",
                    example = "120") long expiresInSeconds,
            Member member) {
        @Override
        public String toString() { return "LoginData[redacted]"; }
    }

    @Schema(name = "LoginMemberResponse", description = "로그인한 회원의 기본 정보")
    record Member(
            @Schema(description = "정밀도 손실 없이 전달하는 회원 ID 문자열", example = "1") String memberId,
            @Schema(example = "가입회원") String name,
            @Schema(example = "USER", allowableValues = {"USER", "ADMIN"},
                    requiredMode = Schema.RequiredMode.REQUIRED) String role) {}
}
