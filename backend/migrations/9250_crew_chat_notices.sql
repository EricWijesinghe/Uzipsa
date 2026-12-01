-- M3.5 crew comms. A crew thread is one team leader's (pro_id) or one pool worker's (member_id) chat with the office:
-- one per person, never tied to a booking. Crew members write as sender 'crew'. Office notices for crews live in their
-- own table so no public content route can ever list them. CHECKs are swapped NOT VALID then VALIDATE (house rule).
ALTER TABLE chat_threads ADD COLUMN member_id UUID REFERENCES team_members (id) ON DELETE CASCADE;

ALTER TABLE chat_threads DROP CONSTRAINT chat_threads_audience_check;
ALTER TABLE chat_threads
    ADD CONSTRAINT chat_threads_audience_check CHECK (audience IN ('customer', 'partner', 'crew')) NOT VALID;
ALTER TABLE chat_threads VALIDATE CONSTRAINT chat_threads_audience_check;

ALTER TABLE chat_threads DROP CONSTRAINT chat_threads_check;
ALTER TABLE chat_threads
    ADD CONSTRAINT chat_threads_check CHECK (
        (audience = 'customer' AND user_id IS NOT NULL)
        OR (audience = 'partner' AND pro_id IS NOT NULL)
        OR (audience = 'crew' AND user_id IS NULL AND booking_id IS NULL AND ((pro_id IS NULL) <> (member_id IS NULL)))
    ) NOT VALID;
ALTER TABLE chat_threads VALIDATE CONSTRAINT chat_threads_check;

CREATE UNIQUE INDEX chat_threads_crew_leader_uidx ON chat_threads (pro_id) WHERE audience = 'crew' AND pro_id IS NOT NULL;
CREATE UNIQUE INDEX chat_threads_crew_member_uidx ON chat_threads (member_id) WHERE audience = 'crew' AND member_id IS NOT NULL;

ALTER TABLE chat_messages DROP CONSTRAINT chat_messages_sender_check;
ALTER TABLE chat_messages
    ADD CONSTRAINT chat_messages_sender_check CHECK (sender IN ('customer', 'partner', 'staff', 'system', 'crew')) NOT VALID;
ALTER TABLE chat_messages VALIDATE CONSTRAINT chat_messages_sender_check;

CREATE TABLE crew_notices (
    id          BIGSERIAL PRIMARY KEY,
    audience    TEXT NOT NULL DEFAULT 'all' CHECK (audience IN ('all', 'leaders', 'workers')),
    title       TEXT NOT NULL CHECK (char_length(title) BETWEEN 1 AND 100),
    body        TEXT NOT NULL CHECK (char_length(body) BETWEEN 1 AND 4000),
    pinned      BOOLEAN NOT NULL DEFAULT FALSE,
    active      BOOLEAN NOT NULL DEFAULT TRUE,
    created_by  UUID REFERENCES staff (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX crew_notices_list_idx ON crew_notices (pinned DESC, created_at DESC) WHERE active;
