package com.kuleanasystems.auth.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class ResetPasswordRequest {

    @NotBlank(message = "Username is required.")
    private String username;

    @NotBlank(message = "New password is required.")
    private String newPassword;

    @NotEmpty(message = "Security question answers are required.")
    @Size(min = 2, message = "At least 2 security question answers are required.")
    @Valid
    private List<SecurityAnswerDto> answers;

    @Data
    public static class SecurityAnswerDto {
        @NotBlank(message = "Security question is required.")
        private String question;

        @NotBlank(message = "Security answer is required.")
        private String answer;
    }
}
