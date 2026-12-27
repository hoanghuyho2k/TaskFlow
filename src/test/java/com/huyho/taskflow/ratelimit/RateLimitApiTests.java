package com.huyho.taskflow.ratelimit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.huyho.taskflow.support.TestcontainersConfiguration;

@ActiveProfiles("test")
@SpringBootTest(properties = {"taskflow.rate-limit.auth.enabled=true", "taskflow.rate-limit.auth.capacity=3"})
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class RateLimitApiTests {

    private static final String WRONG_LOGIN = "{\"email\":\"nobody@example.com\",\"password\":\"Wrong-password-123\"}";

    @Autowired private MockMvc mvc;

    private static RequestPostProcessor from(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    @Test
    void repeatedLoginAttemptsFromOneIpAreThrottled() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/auth/login").with(from("203.0.113.10"))
                            .contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/auth/login").with(from("203.0.113.10"))
                        .contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        // Another client is unaffected.
        mvc.perform(post("/api/auth/login").with(from("203.0.113.11"))
                        .contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void limitIsSharedAcrossAuthEndpoints() throws Exception {
        mvc.perform(post("/api/auth/register").with(from("203.0.113.20")).contentType(MediaType.APPLICATION_JSON).content("{}"));
        mvc.perform(post("/api/auth/refresh").with(from("203.0.113.20")).contentType(MediaType.APPLICATION_JSON).content("{}"));
        mvc.perform(post("/api/auth/login").with(from("203.0.113.20")).contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN));
        mvc.perform(post("/api/auth/login").with(from("203.0.113.20")).contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void nonAuthEndpointsAreNotLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/actuator/health").with(from("203.0.113.30"))).andExpect(status().isOk());
        }
    }
}
