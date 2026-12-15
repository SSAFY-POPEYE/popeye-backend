package com.popeye.backend.member;

import java.util.Locale;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.annotation.JsonDeserialize;

@Schema(name = "SignupRequest", description = "회원가입 필수 정보")
record SignupRequest(
        @Schema(description = "앞뒤 공백 제거와 locale 독립적인 소문자 정규화 후 이메일 형식 검사·저장. 대소문자 무관 중복 불가",
                example = "member@example.test", format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 254, message = "이메일은 254자 이하여야 합니다.")
        @JsonDeserialize(using = SignupStringDeserializer.class) String email,
        @Schema(description = "최소 8자, UTF-8 최대 72바이트. 한글·공백·제어(Cc)·서식(Cf) 문자 불가. "
                + "ZWJ 조합 이모지도 거절. 문자 종류 조합 의무나 원문 변형 없음",
                example = "Example!123", format = "password", minLength = 8,
                accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "비밀번호를 입력해 주세요.")
        @Pattern(regexp = "(?U)[^\\p{IsHangul}\\s\\p{Cc}\\p{Cf}]{8,}",
                message = "비밀번호는 8자 이상이며 한글, 공백, 제어·서식 문자를 포함할 수 없어요.")
        @Utf8ByteLength(max = 72, message = "비밀번호는 UTF-8 기준 72바이트 이하여야 해요.")
        @JsonDeserialize(using = SignupStringDeserializer.class) String password,
        @Schema(description = "앞뒤 공백 제거 후 비어 있지 않은 이름", example = "가입회원",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100, message = "이름은 100자 이하여야 합니다.")
        @JsonDeserialize(using = SignupStringDeserializer.class) String name,
        @Schema(description = "실제 날짜, Asia/Seoul 기준 오늘보다 이전", example = "2000-01-01",
                format = "date", requiredMode = Schema.RequiredMode.REQUIRED)
        @JsonDeserialize(using = SignupStringDeserializer.class) String birthDate,
        @Schema(description = "현재 DB에서 허용하는 성별 선택지", example = "UNDISCLOSED",
                allowableValues = {"FEMALE", "MALE", "UNDISCLOSED"}, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "성별을 선택해 주세요.")
        @Pattern(regexp = "FEMALE|MALE|UNDISCLOSED", message = "성별은 FEMALE, MALE, UNDISCLOSED 중 하나여야 합니다.")
        @JsonDeserialize(using = SignupStringDeserializer.class) String gender,
        @Schema(description = "하이픈 없는 ASCII 숫자 10~11자리", example = "01012345678",
                minLength = 10, maxLength = 11, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "전화번호를 입력해 주세요.")
        @Pattern(regexp = "[0-9]{10,11}", message = "전화번호는 숫자 10~11자리여야 합니다.")
        @JsonDeserialize(using = SignupStringDeserializer.class) String phone) {

    SignupRequest {
        email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
        name = name == null ? null : name.strip();
    }

    @Override
    public String toString() {
        return "SignupRequest[redacted]";
    }
}
