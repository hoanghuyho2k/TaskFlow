# Login and bearer authentication

Before starting Java, generate a local signing key in the same terminal:

```sh
export JWT_SECRET="$(openssl rand -base64 32)"
./mvnw spring-boot:run
```

Startup requires a Base64-encoded key of at least 32 random bytes. Keep the key
private and stable for tokens to remain valid across restarts. Regenerating it
invalidates previously issued tokens. Do not commit it. Tests use a separate,
explicit test profile and a test-only key.

Log in with the User you already registered:

```sh
curl -i -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"learner@example.com","password":"Example-password-123!"}'
```

The response contains `accessToken`, `tokenType: "Bearer"`, and `expiresIn: 900`
(seconds). Copy the accessToken into Swagger UI's **Authorize** dialog. Enter
only the token; Swagger supplies the Bearer prefix. For curl:

```sh
curl -i http://localhost:8080/api/projects \
  -H 'Authorization: Bearer YOUR_ACCESS_TOKEN'
```

Project and Task endpoints now require authentication. Registration, login,
Actuator health, and API documentation are public. Missing or invalid bearer
tokens return 401 Problem Details and a `WWW-Authenticate: Bearer` header.
Wrong passwords and unknown emails return the same `Invalid email or password`
response. Unknown emails still perform a dummy password-hash comparison to reduce
the obvious timing difference; this does not guarantee identical timing.

JWTs are signed, not encrypted. Claims contain only User ID as `sub`, issuer,
audience, issue time, and expiry. Spring validates HS256 signatures, issuer,
audience, subject format, and timestamps (with its standard clock tolerance).
Passwords and hashes are never token claims. The access token expires after 15 minutes.

Login also returns an opaque `refreshToken` (256 random bits, valid for 7 days).
Exchange it at `POST /api/auth/refresh` for a new access token and a new refresh
token; the presented one is revoked (rotation). Only a SHA-256 hash of each refresh
token is stored. Tokens from one login share a family: if an already-rotated token is
presented again, it was probably copied, so every token in that family is revoked and
the user must sign in again. `POST /api/auth/logout` revokes the family. Concurrent
refreshes with the same token are serialised by a row lock, so only one succeeds.
Access tokens stay valid until they expire (at most 15 minutes) after logout, the
usual trade-off for stateless JWTs. Deleted Users are not yet checked on each request.

Security is stateless: no server session or authentication cookie is created.
CSRF protection is disabled because authentication uses an explicitly supplied
Authorization header. Do not switch to cookie-based authentication without
revisiting CSRF. `POST /api/auth/**` is rate-limited per client IP (10 requests per minute by default,
returning 429 with `Retry-After`). HTTPS is provided by the hosting platform.

Authentication establishes the caller's identity. Authorization is ownership-based:
each Project belongs to the User who created it, and requests for another User's
Projects or Tasks return 404 so their existence is not revealed.

Your old unauthenticated curl examples now need an Authorization header. User
registration remains public, but it does not itself issue a token.
