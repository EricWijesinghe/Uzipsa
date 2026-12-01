-- M3.3 worker pool. The admin sets each pool worker's base day wage; a day offered to the worker copies it into
-- crew_days.wage (the leader pays the crew, this server records days and wages only). offered_at starts the clock for the
-- 23:00 auto-accept (a re-offer after a rejection restarts it); reminded_at marks the 19:00 next-day reminder as sent.
-- crew_days_off holds the days a worker cannot work; crew_requests holds a leader's asks for workers (member_id set:
-- a proposal of that worker), which the office approves into offers or declines.
ALTER TABLE team_members ADD COLUMN base_day_wage BIGINT;
ALTER TABLE team_members ADD CONSTRAINT team_members_base_day_wage_check CHECK (base_day_wage >= 0) NOT VALID;
-- The column is new and empty, so the check validates at once (NOT VALID first keeps the add lock short).
ALTER TABLE team_members VALIDATE CONSTRAINT team_members_base_day_wage_check;

ALTER TABLE crew_days ADD COLUMN offered_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE crew_days ADD COLUMN reminded_at TIMESTAMPTZ;

CREATE TABLE crew_days_off (
    member_id  UUID NOT NULL REFERENCES team_members (id) ON DELETE CASCADE,
    day        DATE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (member_id, day)
);

CREATE TABLE crew_requests (
    id         BIGSERIAL PRIMARY KEY,
    pro_id     UUID NOT NULL REFERENCES pros (id),
    work_date  DATE NOT NULL,
    member_id  UUID REFERENCES team_members (id) ON DELETE CASCADE,
    headcount  SMALLINT NOT NULL DEFAULT 1 CHECK (headcount BETWEEN 1 AND 20),
    note       TEXT CHECK (char_length(note) <= 300),
    status     TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'approved', 'declined', 'cancelled')),
    decided_by UUID REFERENCES staff (id),
    decided_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX crew_requests_open_idx ON crew_requests (work_date) WHERE status = 'open';
CREATE INDEX crew_requests_leader_idx ON crew_requests (pro_id, work_date);
CREATE UNIQUE INDEX crew_requests_one_open_proposal ON crew_requests (pro_id, member_id, work_date) WHERE status = 'open' AND member_id IS NOT NULL;
