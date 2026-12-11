package com.popeye.backend.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

record LoginRequest(
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 254, message = "이메일은 254자 이하여야 합니다.")
        @JsonDeserialize(using = LoginStringDeserializer.class) String email,
        @NotBlank(message = "비밀번호를 입력해 주세요.")
        @JsonDeserialize(using = LoginStringDeserializer.class) String password) {
    LoginRequest {
        email = email == null ? null : email.strip();
    }
    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
