package com.huyho.taskflow.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.huyho.taskflow.support.TestcontainersConfiguration;
import com.huyho.taskflow.user.User;
import com.huyho.taskflow.user.UserRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Not @Transactional: refresh rotation and revocation must survive real commits. */
@ActiveProfiles("test")
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class RefreshTokenApiTests {

    private static final String PASSWORD = "Example-password-123!";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private UserRepository users;
    @Autowired private RefreshTokenRepository refreshTokens;
    @Autowired private PasswordEncoder passwords;
    @Autowired private LoginService loginService;

    private User user;

    @BeforeEach
    void createUser() {
        user = users.save(new User("refresh-" + UUID.randomUUID() + "@example.com", "Refresher",
                passwords.encode(PASSWORD)));
    }

    @AfterEach
    void deleteUser() {
        users.deleteById(user.getId()); // cascades to refresh_tokens
    }

    private JsonNode login() throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.refreshExpiresIn").value(604800))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private org.springframework.test.web.servlet.ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + token + "\"}"));
    }

    private JsonNode refreshOk(String token) throws Exception {
        String body = refresh(token).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    @Test
    void refreshRotatesTokensAndNewAccessTokenWorks() throws Exception {
        String first = login().get("refreshToken").asText();
        JsonNode rotated = refreshOk(first);
        assertThat(rotated.get("refreshToken").asText()).isNotEqualTo(first);
        assertThat(rotated.get("displayName").asText()).isEqualTo("Refresher");
        mvc.perform(get("/api/projects").header("Authorization", "Bearer " + rotated.get("accessToken").asText()))
                .andExpect(status().isOk());
    }

    @Test
    void reusingARotatedTokenRevokesTheWholeSession() throws Exception {
        String first = login().get("refreshToken").asText();
        String second = refreshOk(first).get("refreshToken").asText();

        // An attacker replays the stolen, already-rotated token.
        refresh(first).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        // The legitimate client's current token is revoked too, forcing a fresh login.
        refresh(second).andExpect(status().isUnauthorized());
    }

    @Test
    void reuseDetectionOnlyRevokesTheAffectedLogin() throws Exception {
        String laptop = login().get("refreshToken").asText();
        String phone = login().get("refreshToken").asText();
        refreshOk(laptop);
        refresh(laptop).andExpect(status().isUnauthorized());
        refreshOk(phone);
    }

    @Test
    void logoutRevokesTheSessionAndIsIdempotent() throws Exception {
        String token = login().get("refreshToken").asText();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + token + "\"}"))
                    .andExpect(status().isNoContent());
        }
        refresh(token).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"never-issued\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void expiredAndUnknownTokensAreRejected() throws Exception {
        Instant past = Instant.now().minusSeconds(3600);
        refreshTokens.save(new RefreshToken(user, UUID.randomUUID(), LoginService.hash("expired-token"),
                past.minusSeconds(60), past));
        refresh("expired-token").andExpect(status().isUnauthorized());
        refresh("unknown-token").andExpect(status().isUnauthorized());
    }

    @Test
    void invalidRequestBodiesAreRejected() throws Exception {
        for (String body : new String[]{"{}", "{\"refreshToken\":\"  \"}", "{\"refreshToken\":\"" + "x".repeat(129) + "\"}"}) {
            mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void onlyTheTokenHashIsStored() throws Exception {
        String raw = login().get("refreshToken").asText();
        assertThat(refreshTokens.findByTokenHash(raw)).isEmpty();
        assertThat(refreshTokens.findByTokenHash(LoginService.hash(raw))).isPresent();
    }

    @Test
    void concurrentRefreshesWithTheSameTokenRotateItOnlyOnce() throws Exception {
        String token = login().get("refreshToken").asText();
        int threads = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            Callable<Boolean> attempt = () -> {
                start.await();
                try {
                    loginService.refresh(token);
                    return true;
                } catch (InvalidRefreshTokenException expected) {
                    return false;
                }
            };
            for (int i = 0; i < threads; i++) results.add(pool.submit(attempt));
            start.countDown();
            long successes = 0;
            for (Future<Boolean> result : results) if (result.get()) successes++;
            // The row lock serialises the attempts: one wins, the rest see a revoked token.
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
