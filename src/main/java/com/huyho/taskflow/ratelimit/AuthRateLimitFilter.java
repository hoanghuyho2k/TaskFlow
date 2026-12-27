package com.huyho.taskflow.ratelimit;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * Limits unauthenticated auth endpoints per client IP to slow password guessing and
 * registration abuse. Returns 429 Problem Details with a Retry-After header.
 */
@Component
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private final TokenBucketRateLimiter limiter;
    private final ObjectMapper mapper;
    private final boolean enabled;

    public AuthRateLimitFilter(ObjectMapper mapper,
                               @Value("${taskflow.rate-limit.auth.enabled:true}") boolean enabled,
                               @Value("${taskflow.rate-limit.auth.capacity:10}") long capacity,
                               @Value("${taskflow.rate-limit.auth.refill-period:PT1M}") Duration refillPeriod) {
        this.mapper = mapper;
        this.enabled = enabled;
        this.limiter = new TokenBucketRateLimiter(capacity, refillPeriod, Clock.systemUTC());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled || !"POST".equals(request.getMethod()) || !request.getRequestURI().startsWith("/api/auth/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // getRemoteAddr honours X-Forwarded-For only when server.forward-headers-strategy trusts the proxy.
        TokenBucketRateLimiter.Decision decision = limiter.tryConsume(request.getRemoteAddr());
        if (decision.allowed()) {
            response.setHeader("X-RateLimit-Remaining", Long.toString(decision.remaining()));
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(decision.retryAfterSeconds()));
        response.setContentType("application/problem+json");
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                "Too many authentication attempts. Try again later.");
        problem.setInstance(URI.create(request.getRequestURI()));
        mapper.writeValue(response.getOutputStream(), problem);
    }

    @Scheduled(fixedDelayString = "PT5M")
    void evictIdleBuckets() {
        limiter.evictIdle();
    }
}
