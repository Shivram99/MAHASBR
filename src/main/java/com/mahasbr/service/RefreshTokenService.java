package com.mahasbr.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.mahasbr.entity.RefreshTokenEntity;
import com.mahasbr.repository.RefreshTokenRepository;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;

/**
 * Long-lived, opaque refresh tokens. The browser holds the raw value in an HttpOnly cookie; only its
 * SHA-256 hash is stored here, so a database leak does not expose usable tokens.
 *
 * Every refresh rotates the token: a new one is issued and the old one is kept for a short grace window
 * (so two parallel refreshes, e.g. from two tabs, do not log the user out) and then stops working.
 */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    /** Refresh token validity. Each rotation starts a new window, so an active user stays signed in. */
    private static final long REFRESH_TOKEN_VALIDITY_MS = 30L * 60 * 1000;

    /** How long a just-rotated token still works, to absorb parallel refresh calls. */
    private static final long ROTATION_GRACE_MS = 30L * 1000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepository refreshTokenRepository;

    public long getValidityMs() {
        return REFRESH_TOKEN_VALIDITY_MS;
    }

    /** Creates a refresh token and returns the RAW value to hand to the client (it is stored hashed). */
    @Transactional
    public String createRefreshToken(String username) {
        byte[] bytes = new byte[48];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        RefreshTokenEntity entity = new RefreshTokenEntity();
        entity.setUsername(username);
        entity.setToken(hash(rawToken));
        entity.setExpiryDate(Instant.now().plusMillis(REFRESH_TOKEN_VALIDITY_MS));
        refreshTokenRepository.save(entity);
        return rawToken;
    }

    /** Finds a still-valid refresh token by its raw value. */
    public Optional<RefreshTokenEntity> findValid(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return refreshTokenRepository.findByToken(hash(rawToken))
                .filter(token -> token.getExpiryDate().isAfter(Instant.now()));
    }

    /**
     * Rotates: issues a new raw token for the same user and shortens the old one to the grace window.
     * Call only with an entity returned by {@link #findValid(String)}.
     */
    @Transactional
    public String rotate(RefreshTokenEntity current) {
        Instant graceEnd = Instant.now().plusMillis(ROTATION_GRACE_MS);
        if (current.getExpiryDate().isAfter(graceEnd)) {
            current.setExpiryDate(graceEnd);
            refreshTokenRepository.save(current);
        }
        return createRefreshToken(current.getUsername());
    }

    /** Revokes every refresh token of a user (logout). */
    @Transactional
    public void revoke(String username) {
        refreshTokenRepository.deleteByUsername(username);
    }

    /** Revokes the user that owns this raw token, if it is known. Returns that username. */
    @Transactional
    public Optional<String> revokeByRawToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        Optional<String> username = refreshTokenRepository.findByToken(hash(rawToken))
                .map(RefreshTokenEntity::getUsername);
        username.ifPresent(refreshTokenRepository::deleteByUsername);
        return username;
    }

    private static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
