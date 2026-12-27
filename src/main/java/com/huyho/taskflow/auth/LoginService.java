package com.huyho.taskflow.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.huyho.taskflow.config.JwtConfiguration;
import com.huyho.taskflow.user.User;
import com.huyho.taskflow.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues short-lived JWT access tokens and long-lived rotating refresh tokens.
 *
 * <p>Each refresh revokes the presented token and issues a new one in the same
 * family. Presenting an already-revoked token means it was copied and replayed,
 * so the whole family (that login session) is revoked.
 */
@Service
public class LoginService {
    static final long ACCESS_TOKEN_SECONDS = 900;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final Duration refreshTokenTtl;
    private final String dummyHash;

    public LoginService(UserRepository users, RefreshTokenRepository refreshTokens, PasswordEncoder passwords,
                        JwtEncoder encoder, @Value("${taskflow.auth.refresh-token-ttl:P7D}") Duration refreshTokenTtl) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwords = passwords;
        this.encoder = encoder;
        this.refreshTokenTtl = refreshTokenTtl;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public LoginResponse login(LoginRequest request) {
        User user = users.findByEmail(User.normalizeEmail(request.email())).orElse(null);
        // Always run bcrypt so response time does not reveal whether the email exists.
        boolean matches = passwords.matches(request.password(), user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches) throw new InvalidCredentialsException();
        return issueTokens(user, UUID.randomUUID(), Instant.now());
    }

    // Commit the family revocation even though the caller receives an error.
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public LoginResponse refresh(String rawRefreshToken) {
        Instant now = Instant.now();
        RefreshToken token = refreshTokens.findByTokenHashForUpdate(hash(rawRefreshToken))
                .orElseThrow(InvalidRefreshTokenException::new);
        if (token.isRevoked()) {
            refreshTokens.revokeFamily(token.getFamilyId(), now);
            throw new InvalidRefreshTokenException();
        }
        if (token.isExpired(now)) {
            throw new InvalidRefreshTokenException();
        }
        token.revoke(now);
        return issueTokens(token.getUser(), token.getFamilyId(), now);
    }

    /** Revokes every refresh token from the same login. Unknown tokens are ignored so logout is idempotent. */
    @Transactional
    public void logout(String rawRefreshToken) {
        refreshTokens.findByTokenHash(hash(rawRefreshToken))
                .ifPresent(token -> refreshTokens.revokeFamily(token.getFamilyId(), Instant.now()));
    }

    /** Expired tokens can never be used again; keep them a day for reuse detection, then purge. */
    @Scheduled(cron = "${taskflow.auth.refresh-token-cleanup-cron:0 0 3 * * *}")
    @Transactional
    public void purgeExpiredRefreshTokens() {
        refreshTokens.deleteExpiredBefore(Instant.now().minus(Duration.ofDays(1)));
    }

    private LoginResponse issueTokens(User user, UUID familyId, Instant now) {
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(JwtConfiguration.ISSUER)
                .audience(List.of(JwtConfiguration.AUDIENCE)).subject(user.getId().toString())
                .issuedAt(now).expiresAt(now.plusSeconds(ACCESS_TOKEN_SECONDS)).build();
        String accessToken = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();

        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokens.save(new RefreshToken(user, familyId, hash(refreshToken), now, now.plus(refreshTokenTtl)));

        return new LoginResponse(accessToken, "Bearer", ACCESS_TOKEN_SECONDS, user.getDisplayName(),
                refreshToken, refreshTokenTtl.toSeconds());
    }

    // Refresh tokens carry 256 bits of entropy, so a fast hash is sufficient (no bcrypt needed).
    static String hash(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
