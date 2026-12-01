package de.kifo.solato.features.auth.repository;

import de.kifo.solato.features.auth.model.PasswordResetToken;
import lombok.NonNull;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PasswordResetTokenRepository extends JpaRepository<@NonNull PasswordResetToken, @NonNull Long> {

    Optional<PasswordResetToken> findByEmail(String email);

    void deleteByEmail(String email);
}
