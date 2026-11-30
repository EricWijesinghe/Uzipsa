-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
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
-- Only cash the leader kept can leave the office owed money (net below zero).
ALTER TABLE settlements ADD CONSTRAINT settlements_net_check CHECK (net >= 0 OR settle_kind = 'leader_collected') NOT VALID;
-- 0084 pinned net to gross - fee + tip; a leader_collected row instead carries what the leader owes, so only it is exempt.
ALTER TABLE settlements DROP CONSTRAINT settlements_money_consistent;
ALTER TABLE settlements ADD CONSTRAINT settlements_money_consistent
    CHECK (gross >= 0 AND fee >= 0 AND (net = gross - fee + tip OR settle_kind = 'leader_collected')) NOT VALID;
ALTER TABLE settlements VALIDATE CONSTRAINT settlements_money_consistent;
ALTER TABLE settlements DROP CONSTRAINT settlements_state_check;
ALTER TABLE settlements ADD CONSTRAINT settlements_state_check
    CHECK (state IN ('waiting_balance', 'pending', 'paid', 'held', 'offset')) NOT VALID;

ALTER TABLE payout_accounts
    ADD COLUMN changed_at  TIMESTAMPTZ,
    ADD COLUMN approved_by UUID,
    ADD COLUMN approved_at TIMESTAMPTZ;
