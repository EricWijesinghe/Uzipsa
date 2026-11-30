-- How a settlement's money was collected. toss and office_collected rows are paid out as today. Cash the team leader
-- kept (leader_collected) is a receivable, never a payout: such a row is written in the new state offset, and the check
-- below keeps it out of pending, the only state a payout run takes. office_due is what the leader owes the office.
-- payout_accounts gets the maker-checker fields for a payee account change (changed_at starts the cooldown).
ALTER TABLE settlements
    ADD COLUMN settle_kind    TEXT NOT NULL DEFAULT 'toss',
    ADD COLUMN expense_amount BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN expense_note   TEXT,
    ADD COLUMN settled_by     UUID,
    ADD COLUMN office_due     BIGINT NOT NULL DEFAULT 0;
ALTER TABLE settlements ADD CONSTRAINT settlements_settle_kind_check
    CHECK (settle_kind IN ('toss', 'office_collected', 'leader_collected')) NOT VALID;
ALTER TABLE settlements ADD CONSTRAINT settlements_office_money_check CHECK (expense_amount >= 0 AND office_due >= 0) NOT VALID;
ALTER TABLE settlements ADD CONSTRAINT settlements_leader_cash_check CHECK (settle_kind <> 'leader_collected' OR state <> 'pending') NOT VALID;
ALTER TABLE settlements DROP CONSTRAINT settlements_state_check;
ALTER TABLE settlements ADD CONSTRAINT settlements_state_check
    CHECK (state IN ('waiting_balance', 'pending', 'paid', 'held', 'offset')) NOT VALID;

ALTER TABLE payout_accounts
    ADD COLUMN changed_at  TIMESTAMPTZ,
    ADD COLUMN approved_by UUID,
    ADD COLUMN approved_at TIMESTAMPTZ;
