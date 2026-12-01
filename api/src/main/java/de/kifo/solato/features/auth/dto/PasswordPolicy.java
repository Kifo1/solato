package de.kifo.solato.features.auth.dto;

public final class PasswordPolicy {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 64;
    public static final String PASSWORD_REGEX = "^(?=.*\\d)(?=.*[a-z])(?=.*[A-Z])(?=.*[^a-zA-Z0-9\\s]).*$";
    public static final String PASSWORD_SIZE_MESSAGE = "Password must have between 8 and 64 characters";
    public static final String PASSWORD_PATTERN_MESSAGE =
            "Password must contain at least one uppercase letter, one lowercase letter, one number, and one special character (any printable symbol other than letters, digits, or spaces).";

    private PasswordPolicy() {
    }
}
