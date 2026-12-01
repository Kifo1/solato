package de.kifo.solato.features.auth.service;

import de.kifo.solato.features.auth.dto.*;
import de.kifo.solato.features.auth.model.PasswordResetToken;
import de.kifo.solato.features.auth.model.PendingRegistration;
import de.kifo.solato.features.auth.model.RefreshToken;
import de.kifo.solato.features.auth.model.User;
import de.kifo.solato.features.auth.repository.PasswordResetTokenRepository;
import de.kifo.solato.features.auth.repository.PendingRegistrationRepository;
import de.kifo.solato.features.auth.repository.RefreshTokenRepository;
import de.kifo.solato.features.auth.repository.UserRepository;
import jakarta.transaction.Transactional;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final long CODE_EXPIRY_SECONDS = 15 * 60L;

    private final JwtService jwtService;
    private final EmailService emailService;
    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PendingRegistrationRepository pendingRegistrationRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final PasswordEncoder passwordEncoder;

    private final SecureRandom secureRandom = new SecureRandom();

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (userRepository.existsByEmail(request.email())) {
            return new AuthResponse("E-Mail already in use.", false);
        }

        String email = request.email();
        String verifyCode = generateVerifyCode();

        PendingRegistration pending = pendingRegistrationRepository.findByEmail(email)
                .orElseGet(PendingRegistration::new);

        pending.setEmail(email);
        pending.setPassword(passwordEncoder.encode(request.password()));
        pending.setVerificationCode(verifyCode);
        pending.setExpiryDate(Instant.now().plusSeconds(CODE_EXPIRY_SECONDS));

        pendingRegistrationRepository.save(pending);
        emailService.sendVerificationCode(email, verifyCode);

        return new AuthResponse("User successful registered", true);
    }

    @Transactional
    public AuthResponse verifyAndRegister(VerifyRequest request) {
        Optional<PendingRegistration> pendingRegistrationOptional = pendingRegistrationRepository.findByEmail(request.email());

        if (pendingRegistrationOptional.isEmpty()) {
            return new AuthResponse("No pending verification found for this E-Mail.", false);
        }

        PendingRegistration pendingRegistration = pendingRegistrationOptional.get();

        if (Instant.now().isAfter(pendingRegistration.getExpiryDate())) {
            pendingRegistrationRepository.delete(pendingRegistration);
            return new AuthResponse("Verification code expired. Please register again.", false);
        }

        if (!constantTimeEquals(pendingRegistration.getVerificationCode(), request.code())) {
            return new AuthResponse("Invalid verification code.", false);
        }

        User user = new User();
        user.setEmail(pendingRegistration.getEmail());
        user.setPassword(pendingRegistration.getPassword());
        userRepository.save(user);

        pendingRegistrationRepository.delete(pendingRegistration);

        String accessToken = jwtService.generateToken(user.getEmail());
        String refreshToken = createRefreshToken(user);

        return new AuthResponse("Registration completed.", true, accessToken, refreshToken);
    }

    public AuthResponse login(LoginRequest request) {
        Optional<User> userOptional = userRepository.findByEmail(request.email());

        if (userOptional.isEmpty()) {
            return new AuthResponse("Invalid E-Mail", false);
        }

        User user = userOptional.get();

        if (!passwordEncoder.matches(request.password(), user.getPassword())) {
            return new AuthResponse("Invalid E-Mail or password", false);
        }

        String accessToken = jwtService.generateToken(user.getEmail());
        String refreshToken = createRefreshToken(user);

        return new AuthResponse("Login successful", true, accessToken, refreshToken);
    }

    @Transactional
    public AuthResponse refreshAuthentication(String oldRefreshTokenStr) {
        Optional<RefreshToken> refreshTokenOptional = refreshTokenRepository.findByToken(oldRefreshTokenStr);
        if (refreshTokenOptional.isEmpty()) {
            return new AuthResponse("Refresh token not found", false);
        }

        RefreshToken oldRefreshToken = refreshTokenOptional.get();
        if (oldRefreshToken.isRevoked()) {
            return new AuthResponse("Refresh token has been revoked and therefor is invalid.", false);
        }

        if (Instant.now().isAfter(oldRefreshToken.getExpiryDate())) {
            return new AuthResponse("Refresh token expired", false);
        }

        if (Instant.now().isAfter(oldRefreshToken.getLastUsedAt().plus(60, ChronoUnit.DAYS))) {
            return new AuthResponse("Session expired due to 60 days of inactivity", false);
        }

        oldRefreshToken.setRevoked(true);
        refreshTokenRepository.save(oldRefreshToken);

        User user = oldRefreshToken.getUser();
        String newAccessToken = jwtService.generateToken(user.getEmail());
        String newRefreshToken = createRefreshToken(user);

        return new AuthResponse("Token refreshed", true, newAccessToken, newRefreshToken);
    }

    @Transactional
    public AuthResponse forgotPassword(ForgotPasswordRequest request) {
        String email = request.email();
        Optional<User> userOptional = userRepository.findByEmail(email);

        if (userOptional.isPresent()) {
            String resetCode = generateVerifyCode();

            PasswordResetToken resetToken = passwordResetTokenRepository.findByEmail(email)
                    .orElseGet(PasswordResetToken::new);

            resetToken.setEmail(email);
            resetToken.setCode(resetCode);
            resetToken.setExpiryDate(Instant.now().plusSeconds(CODE_EXPIRY_SECONDS));

            passwordResetTokenRepository.save(resetToken);
            emailService.sendPasswordResetCode(email, resetCode);
        }

        return new AuthResponse("If an account with this email exists, a reset code has been sent.", true);
    }

    @Transactional
    public AuthResponse resetPassword(ResetPasswordRequest request) {
        Optional<PasswordResetToken> resetTokenOptional = passwordResetTokenRepository.findByEmail(request.email());

        if (resetTokenOptional.isEmpty()) {
            return new AuthResponse("Invalid or expired reset code.", false);
        }

        PasswordResetToken resetToken = resetTokenOptional.get();

        if (Instant.now().isAfter(resetToken.getExpiryDate())) {
            passwordResetTokenRepository.delete(resetToken);
            return new AuthResponse("Reset code expired. Please request a new one.", false);
        }

        if (!constantTimeEquals(resetToken.getCode(), request.code())) {
            return new AuthResponse("Invalid reset code.", false);
        }

        Optional<User> userOptional = userRepository.findByEmail(request.email());
        if (userOptional.isEmpty()) {
            passwordResetTokenRepository.delete(resetToken);
            return new AuthResponse("Invalid or expired reset code.", false);
        }

        User user = userOptional.get();
        user.setPassword(passwordEncoder.encode(request.password()));
        userRepository.save(user);

        passwordResetTokenRepository.delete(resetToken);
        refreshTokenRepository.deleteAllByUser(user);

        return new AuthResponse("Password has been reset successfully.", true);
    }

    private String createRefreshToken(@NotNull User user) {
        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setUser(user);
        refreshToken.setToken(UUID.randomUUID().toString());
        refreshToken.setExpiryDate(Instant.now().plus(365, ChronoUnit.DAYS)); // Refresh token expires after one year
        refreshTokenRepository.save(refreshToken);
        return refreshToken.getToken();
    }

    private String generateVerifyCode() {
        int num = secureRandom.nextInt(1000000);
        return String.format("%06d", num);
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }
}
