package de.kifo.solato.features.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
        @NotBlank(message = "E-Mail cannot be empty")
        @Email(message = "E-Mail is not valid")
        String email,

        @NotBlank(message = "Reset code cannot be empty")
        String code,

        @NotBlank(message = "Password cannot be empty")
        @Size(min = PasswordPolicy.MIN_LENGTH, max = PasswordPolicy.MAX_LENGTH, message = PasswordPolicy.PASSWORD_SIZE_MESSAGE)
        @Pattern(
                regexp = PasswordPolicy.PASSWORD_REGEX,
                message = PasswordPolicy.PASSWORD_PATTERN_MESSAGE
        )
        String password
) {}
