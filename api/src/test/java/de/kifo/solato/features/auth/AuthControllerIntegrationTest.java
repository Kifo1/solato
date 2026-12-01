package de.kifo.solato.features.auth;

import de.kifo.solato.features.auth.dto.ForgotPasswordRequest;
import de.kifo.solato.features.auth.dto.LoginRequest;
import de.kifo.solato.features.auth.dto.RefreshRequest;
import de.kifo.solato.features.auth.dto.RegisterRequest;
import de.kifo.solato.features.auth.dto.ResetPasswordRequest;
import de.kifo.solato.features.auth.dto.VerifyRequest;
import de.kifo.solato.features.auth.model.PasswordResetToken;
import de.kifo.solato.features.auth.model.RefreshToken;
import de.kifo.solato.features.auth.model.User;
import de.kifo.solato.features.auth.repository.PasswordResetTokenRepository;
import de.kifo.solato.features.auth.repository.PendingRegistrationRepository;
import de.kifo.solato.features.auth.repository.RefreshTokenRepository;
import de.kifo.solato.features.auth.repository.UserRepository;
import de.kifo.solato.features.auth.service.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class AuthControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PendingRegistrationRepository pendingRegistrationRepository;

    @Autowired
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private EmailService emailService;

    private static RequestPostProcessor fromIp(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private User createSavedUser(String email, String rawPassword) {
        User user = new User();
        user.setEmail(email);
        user.setPassword(passwordEncoder.encode(rawPassword));
        return userRepository.save(user);
    }

    private RefreshToken createSavedRefreshToken(User user) {
        RefreshToken token = new RefreshToken();
        token.setUser(user);
        token.setToken(UUID.randomUUID().toString());
        token.setExpiryDate(Instant.now().plus(30, ChronoUnit.DAYS));
        return refreshTokenRepository.save(token);
    }

    @Test
    void validationErrorsReturnStructuredAuthResponseAndNeverLogPlaintextPassword(CapturedOutput output) throws Exception {
        String rejectedSecretPassword = "SecretWeakNoSpecialChar99";
        RegisterRequest invalidRequest = new RegisterRequest("not-an-email", rejectedSecretPassword);

        String responseBody = mockMvc.perform(post("/auth/public/register")
                        .with(fromIp("10.10.0.1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.accessToken").isEmpty())
                .andExpect(jsonPath("$.refreshToken").isEmpty())
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode node = jsonMapper.readTree(responseBody);
        assertThat(node.has("accessToken")).isTrue();
        assertThat(node.get("accessToken").isNull()).isTrue();
        assertThat(node.has("refreshToken")).isTrue();
        assertThat(node.get("refreshToken").isNull()).isTrue();
        assertThat(node.get("message").asString())
                .contains("E-Mail is not valid")
                .contains("Password must contain");

        assertThat(output.getAll()).doesNotContain(rejectedSecretPassword);
    }

    @Test
    void loginAndVerifyValidationErrorsReturnAuthResponseFormat() throws Exception {
        mockMvc.perform(post("/auth/public/login")
                        .with(fromIp("10.10.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new LoginRequest("invalid", ""))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        mockMvc.perform(post("/auth/public/verify")
                        .with(fromIp("10.10.0.3"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new VerifyRequest("invalid", ""))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void missingOrMalformedRequestBodyReturnsAuthResponseWith400(CapturedOutput output) throws Exception {
        mockMvc.perform(post("/auth/public/register")
                        .with(fromIp("10.10.0.4"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Request body is missing or malformed."));

        String malformedBodyWithSecret = "{\"email\":\"a@b.com\",\"password\":\"TopSecretPass1!\"";
        mockMvc.perform(post("/auth/public/login")
                        .with(fromIp("10.10.0.5"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedBodyWithSecret))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Request body is missing or malformed."));

        assertThat(output.getAll()).doesNotContain("TopSecretPass1!");
    }

    @Test
    void passwordPolicyAcceptsPasswordManagerSpecialCharacters() throws Exception {
        String[] passwordManagerPasswords = {
                "Abcdef1(g)",
                "Pass1:word<2}",
                "Test-123/?",
                "Bracket[9]~Ok"
        };

        for (int i = 0; i < passwordManagerPasswords.length; i++) {
            String email = "pw-manager-" + i + "@example.com";
            RegisterRequest req = new RegisterRequest(email, passwordManagerPasswords[i]);

            mockMvc.perform(post("/auth/public/register")
                            .with(fromIp("10.10.1." + i))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(req)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            assertThat(pendingRegistrationRepository.findByEmail(email)).isPresent();
        }

        // Whitespace alone does not satisfy the special-character requirement
        RegisterRequest spaceOnlySpecial = new RegisterRequest("space-pw@example.com", "Abcdef12 ");
        mockMvc.perform(post("/auth/public/register")
                        .with(fromIp("10.10.1.99"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(spaceOnlySpecial)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("special character")));
    }

    @Test
    void forgotPasswordReturnsNeutralOkForUnknownEmailWithoutSendingMail() throws Exception {
        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("10.20.0.1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ForgotPasswordRequest("unknown@example.com"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("If an account with this email exists, a reset code has been sent."));

        assertThat(passwordResetTokenRepository.findByEmail("unknown@example.com")).isEmpty();
        verify(emailService, never()).sendPasswordResetCode(anyString(), anyString());
    }

    @Test
    void forgotPasswordValidationErrorReturnsAuthResponse() throws Exception {
        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("10.20.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ForgotPasswordRequest("not-an-email"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("E-Mail is not valid"));
    }

    @Test
    void forgotPasswordCreatesAndOverwritesResetTokenAndSendsEmailForExistingUser() throws Exception {
        String email = "reset-user@example.com";
        createSavedUser(email, "OldPass1!");

        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("10.20.0.3"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ForgotPasswordRequest(email))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("If an account with this email exists, a reset code has been sent."));

        PasswordResetToken firstToken = passwordResetTokenRepository.findByEmail(email).orElseThrow();
        assertThat(firstToken.getCode()).matches("\\d{6}");
        assertThat(firstToken.getExpiryDate()).isAfter(Instant.now().plus(14, ChronoUnit.MINUTES));

        // Second request overwrites the existing entry instead of failing unique constraint
        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("10.20.0.3"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ForgotPasswordRequest(email))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService, times(2)).sendPasswordResetCode(eq(email), codeCaptor.capture());

        PasswordResetToken updatedToken = passwordResetTokenRepository.findByEmail(email).orElseThrow();
        assertThat(updatedToken.getCode()).isEqualTo(codeCaptor.getAllValues().get(1));
    }

    @Test
    void resetPasswordSucceedsUpdatesPasswordDeletesTokenAndRevokesUserRefreshTokens() throws Exception {
        String email = "complete-reset@example.com";
        String otherEmail = "other-user@example.com";
        User user = createSavedUser(email, "OldPassword1!");
        User otherUser = createSavedUser(otherEmail, "OtherPassword1!");

        RefreshToken userToken1 = createSavedRefreshToken(user);
        RefreshToken userToken2 = createSavedRefreshToken(user);
        RefreshToken otherUserToken = createSavedRefreshToken(otherUser);

        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("10.30.0.1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ForgotPasswordRequest(email))))
                .andExpect(status().isOk());

        ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPasswordResetCode(eq(email), codeCaptor.capture());
        String code = codeCaptor.getValue();

        String newPassword = "New(Pass):2026?";
        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("10.30.0.1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ResetPasswordRequest(email, code, newPassword))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Password has been reset successfully."));

        // Consumed reset token is removed
        assertThat(passwordResetTokenRepository.findByEmail(email)).isEmpty();

        // User's refresh tokens are deleted, other user's token remains intact
        assertThat(refreshTokenRepository.findByToken(userToken1.getToken())).isEmpty();
        assertThat(refreshTokenRepository.findByToken(userToken2.getToken())).isEmpty();
        assertThat(refreshTokenRepository.findByToken(otherUserToken.getToken())).isPresent();

        // Refresh attempt with old token fails
        mockMvc.perform(post("/auth/public/refresh")
                        .with(fromIp("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new RefreshRequest(userToken1.getToken()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));

        // Old password fails, new password succeeds
        mockMvc.perform(post("/auth/public/login")
                        .with(fromIp("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new LoginRequest(email, "OldPassword1!"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(post("/auth/public/login")
                        .with(fromIp("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new LoginRequest(email, newPassword))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty());
    }

    @Test
    void resetPasswordRejectsInvalidExpiredAndMissingCodes() throws Exception {
        String email = "invalid-reset@example.com";
        createSavedUser(email, "OldPassword1!");

        // Missing token
        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("10.40.0.1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ResetPasswordRequest(email, "123456", "NewPass1(x)"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Invalid or expired reset code."));

        // Wrong code
        PasswordResetToken validToken = new PasswordResetToken();
        validToken.setEmail(email);
        validToken.setCode("654321");
        validToken.setExpiryDate(Instant.now().plus(10, ChronoUnit.MINUTES));
        passwordResetTokenRepository.save(validToken);

        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("10.40.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ResetPasswordRequest(email, "000000", "NewPass1(x)"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Invalid reset code."));

        // Expired token is rejected and deleted
        validToken.setExpiryDate(Instant.now().minus(1, ChronoUnit.MINUTES));
        passwordResetTokenRepository.save(validToken);

        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("10.40.0.3"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new ResetPasswordRequest(email, "654321", "NewPass1(x)"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Reset code expired. Please request a new one."));

        assertThat(passwordResetTokenRepository.findByEmail(email)).isEmpty();
    }

    @Test
    void resetPasswordEnforcesPasswordPolicyAndNeverLogsRejectedPassword(CapturedOutput output) throws Exception {
        String weakPassword = "weakpasswordwithoutupper1";
        ResetPasswordRequest invalidRequest = new ResetPasswordRequest("user@example.com", "123456", weakPassword);

        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("10.40.0.4"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Password must contain")));

        assertThat(output.getAll()).doesNotContain(weakPassword);
    }

    @Test
    void rateLimitingProtectsVerifyForgotPasswordAndResetPassword() throws Exception {
        String forgotPayload = jsonMapper.writeValueAsString(new ForgotPasswordRequest("rate@example.com"));
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/auth/public/forgot-password")
                            .with(fromIp("198.51.100.10"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(forgotPayload))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/auth/public/forgot-password")
                        .with(fromIp("198.51.100.10"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(forgotPayload))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.accessToken").isEmpty())
                .andExpect(jsonPath("$.refreshToken").isEmpty());

        String resetPayload = jsonMapper.writeValueAsString(new ResetPasswordRequest("rate@example.com", "123456", "ValidPass1(x)"));
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/auth/public/reset-password")
                            .with(fromIp("198.51.100.11"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(resetPayload))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/auth/public/reset-password")
                        .with(fromIp("198.51.100.11"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(resetPayload))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty());

        String verifyPayload = jsonMapper.writeValueAsString(new VerifyRequest("rate@example.com", "123456"));
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/auth/public/verify")
                            .with(fromIp("198.51.100.12"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(verifyPayload))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/auth/public/verify")
                        .with(fromIp("198.51.100.12"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(verifyPayload))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }
}
