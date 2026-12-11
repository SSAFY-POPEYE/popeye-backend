package com.popeye.backend.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "SignupRequest", description = "회원가입 필수 정보")
record SignupRequest(
        @Schema(description = "앞뒤 공백 제거 후 이메일 형식, 대소문자 무관 중복 불가. 점 없는 도메인도 허용",
                example = "member@example.test", format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 254, message = "이메일은 254자 이하여야 합니다.") String email,
        @Schema(description = "8~16자 ASCII 영문·숫자·특수문자. 공백·한글·제어 문자 불가. 문자 종류 조합 의무 없음",
                example = "Example!123", format = "password", minLength = 8, maxLength = 16,
                accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "비밀번호를 입력해 주세요.")
        @Pattern(regexp = "[!-~]{8,16}", message = "비밀번호는 8~16자의 영문, 숫자, 특수문자만 사용할 수 있습니다.") String password,
        @Schema(description = "앞뒤 공백 제거 후 비어 있지 않은 이름", example = "가입회원",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100, message = "이름은 100자 이하여야 합니다.") String name,
        @Schema(description = "실제 날짜, Asia/Seoul 기준 오늘보다 이전", example = "2000-01-01",
                format = "date", requiredMode = Schema.RequiredMode.REQUIRED) String birthDate,
        @Schema(description = "현재 DB에서 허용하는 성별 선택지", example = "UNDISCLOSED",
                allowableValues = {"FEMALE", "MALE", "UNDISCLOSED"}, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "성별을 선택해 주세요.")
        @Pattern(regexp = "FEMALE|MALE|UNDISCLOSED", message = "성별은 FEMALE, MALE, UNDISCLOSED 중 하나여야 합니다.") String gender,
        @Schema(description = "하이픈 없는 ASCII 숫자 10~11자리", example = "01012345678",
                minLength = 10, maxLength = 11, requiredMode = Schema.RequiredMode.REQUIRED)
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
