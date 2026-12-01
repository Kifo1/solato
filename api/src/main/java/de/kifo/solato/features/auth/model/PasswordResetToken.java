package de.kifo.solato.features.auth.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Getter
@Setter
@Table(name = "password_reset_tokens")
public class PasswordResetToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "reset_code", nullable = false)
    private String code;

    @Column(name = "expiry_date", nullable = false)
    private Instant expiryDate;

    @PrePersist
    protected void onCreate() {
        if (this.expiryDate == null) {
            this.expiryDate = Instant.now().plusSeconds(15 * 60); // Code expires after 15 minutes
        }
    }
}
