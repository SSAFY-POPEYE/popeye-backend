package com.popeye.backend.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

record SignupRequest(
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 254, message = "이메일은 254자 이하여야 합니다.") String email,
        @NotNull(message = "비밀번호를 입력해 주세요.")
        @Pattern(regexp = "[!-~]{8,16}", message = "비밀번호는 8~16자의 영문, 숫자, 특수문자만 사용할 수 있습니다.") String password,
        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100, message = "이름은 100자 이하여야 합니다.") String name,
        String birthDate,
        @NotNull(message = "성별을 선택해 주세요.")
        @Pattern(regexp = "FEMALE|MALE|UNDISCLOSED", message = "성별은 FEMALE, MALE, UNDISCLOSED 중 하나여야 합니다.") String gender,
        @NotNull(message = "전화번호를 입력해 주세요.")
        @Pattern(regexp = "[0-9]{10,11}", message = "전화번호는 숫자 10~11자리여야 합니다.") String phone) {

    SignupRequest {
        email = email == null ? null : email.strip();
        name = name == null ? null : name.strip();
    }

    @Override
    public String toString() {
        return "SignupRequest[redacted]";
    }
}
