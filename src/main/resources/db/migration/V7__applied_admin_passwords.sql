-- Every ADMIN_PASSWORD the application has applied, as a BCrypt hash. ADMIN_PASSWORD_ROTATE replaces the admin's
-- password only with a value not applied before, so a flag left switched on cannot undo later password resets.
CREATE TABLE applied_admin_passwords
(
    password_hash VARCHAR(100) NOT NULL,
    applied_at    TIMESTAMPTZ  NOT NULL
);
