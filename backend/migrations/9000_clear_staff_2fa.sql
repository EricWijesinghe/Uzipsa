-- Uzipsa has no two-factor sign-in. Clears the stored second-factor state (TOTP secret, replay step, enrolment,
-- recovery confirmation, step-up stamp, recovery codes) so a rollback to a release that still reads these columns
-- never sends an admin to a code whose secret is gone. Data only: no column is dropped, and nothing new reads them.
UPDATE staff
SET totp_secret = NULL,
    totp_last_step = NULL,
    totp_enabled_at = NULL,
    recovery_confirmed_at = NULL,
    stepup_at = NULL;

DELETE FROM staff_recovery_codes;
