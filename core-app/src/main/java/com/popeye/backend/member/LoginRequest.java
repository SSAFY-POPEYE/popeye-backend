package com.popeye.backend.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "LoginRequest", description = "로그인 자격증명. 모든 필드는 JSON 문자열이어야 합니다.")
record LoginRequest(
        @Schema(description = "회원가입과 동일하게 앞뒤 공백 제거 후 이메일 형식·최대 254자 검사, 대소문자 무관 조회",
                example = "member@example.test", format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 254, message = "이메일은 254자 이하여야 합니다.")
        @JsonDeserialize(using = LoginStringDeserializer.class) String email,
        @Schema(description = "공백뿐인 값과 UTF-8 72바이트 초과는 거절. 원문으로 bcrypt 대조하며 가입용 길이·문자 규칙은 재적용하지 않음",
                example = "Example!123", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY,
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "비밀번호를 입력해 주세요.")
        @Utf8ByteLength(max = 72, message = "비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.")
        @JsonDeserialize(using = LoginStringDeserializer.class) String password) {
    LoginRequest {
        email = email == null ? null : email.strip();
    }
    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
