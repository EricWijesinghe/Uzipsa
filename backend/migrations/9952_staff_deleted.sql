-- x02b: 계정 삭제. A staff row is never removed (audit, refund requests and chats name it): deleting an account switches
-- it off, frees its email and phone for a new account and hides it from the staff list. Additive.
ALTER TABLE staff ADD COLUMN deleted_at TIMESTAMPTZ;
