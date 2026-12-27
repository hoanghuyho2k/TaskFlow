package com.huyho.taskflow.auth;

public class InvalidRefreshTokenException extends RuntimeException {
    public InvalidRefreshTokenException() {
        super("Refresh token is invalid, expired or revoked. Please sign in again.");
    }
}
