package com.huyho.taskflow.auth;

public record LoginResponse(String accessToken, String tokenType, long expiresIn, String displayName,
                            String refreshToken, long refreshExpiresIn) {
    @Override public String toString() { return "LoginResponse[tokens redacted]"; }
}
