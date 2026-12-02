-- Failed logins per client IP address. After 5 in a row, logins from that address are refused until a password
-- reset requested from it is completed; a successful login deletes the row.
CREATE TABLE failed_logins
(
    ip              VARCHAR(45) PRIMARY KEY,
    failures        INT         NOT NULL,
    last_failure_at TIMESTAMPTZ NOT NULL
);

-- Password reset links. Only a SHA-256 hash of the token is stored: the token itself exists only in the email,
-- so someone who reads this table cannot reset passwords.
CREATE TABLE password_reset_tokens
(
    id                BIGSERIAL PRIMARY KEY,
    user_id           BIGINT      NOT NULL REFERENCES users (id),
    token_hash        VARCHAR(64) NOT NULL UNIQUE,
    requested_from_ip VARCHAR(45) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    expires_at        TIMESTAMPTZ NOT NULL,
    used_at           TIMESTAMPTZ
);

-- Limits on how many reset emails are sent per account and per address in the last hour.
CREATE INDEX ix_password_reset_tokens_user_id_created_at ON password_reset_tokens (user_id, created_at);
CREATE INDEX ix_password_reset_tokens_ip_created_at ON password_reset_tokens (requested_from_ip, created_at);
