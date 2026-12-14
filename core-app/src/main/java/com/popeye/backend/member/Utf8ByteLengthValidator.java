package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public final class Utf8ByteLengthValidator implements ConstraintValidator<Utf8ByteLength, String> {
    private int max;

    @Override
    public void initialize(Utf8ByteLength constraint) {
        max = constraint.max();
    }

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        // Required-value validation remains the responsibility of @NotBlank.
        return value == null || value.getBytes(StandardCharsets.UTF_8).length <= max;
    }
}
