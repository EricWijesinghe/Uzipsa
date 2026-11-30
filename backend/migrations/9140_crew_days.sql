-- A DODA worker's day: which team leader (a pros row of kind crew) the worker joins on that date. The office sets it on
-- the assignment board; the worker accepts or rejects it in the team app later (pending until then). One row per
-- worker per day. wage stays NULL until base day wages exist; then it holds that day's pay.
CREATE TABLE crew_days (
    id            BIGSERIAL PRIMARY KEY,
    member_id     UUID NOT NULL REFERENCES team_members (id) ON DELETE CASCADE,
    pro_id        UUID NOT NULL REFERENCES pros (id),
    work_date     DATE NOT NULL,
    wage          BIGINT CHECK (wage >= 0),
    status        TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'accepted', 'rejected', 'auto_accepted')),
    reject_reason TEXT,
    decided_at    TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (member_id, work_date)
);
CREATE INDEX crew_days_day_idx ON crew_days (work_date, pro_id);
