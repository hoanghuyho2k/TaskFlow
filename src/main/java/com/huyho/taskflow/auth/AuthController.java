package com.huyho.taskflow.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Authentication")
public class AuthController {
    private final RegistrationService registration;
    private final LoginService login;

    public AuthController(RegistrationService registration, LoginService login) {
        this.registration = registration;
        this.login = login;
    }

    @PostMapping("/login")
    @Operation(summary = "Log in and receive a 15-minute bearer token and a rotating refresh token")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(login.login(request));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Exchange a refresh token for new tokens",
            description = "Rotates the refresh token: the presented token is revoked and a new one is returned. "
                    + "Reusing a revoked token revokes every token from that login.")
    @ApiResponse(responseCode = "200", description = "New tokens issued", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Refresh token invalid, expired or revoked", content = @Content)
    public ResponseEntity<LoginResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(login.refresh(request.refreshToken()));
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke the refresh token and every token from the same login")
    @ApiResponse(responseCode = "204", description = "Logged out", content = @Content)
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        login.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/register")
    @Operation(summary = "Register a User", description = "Password: at least 12 characters and at most 72 UTF-8 bytes. No login token is issued.")
    @ApiResponse(responseCode = "201", description = "User registered", useReturnTypeSchema = true)
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(registration.register(request));
    }
}
