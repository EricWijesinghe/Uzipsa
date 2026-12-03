-- M7.5 cutover of an old company system (PLAN-final §8): one row per system with the developer's checklist ticks
-- (announced, writes frozen in the old system), the owner's sign-off of the reconciliation report of one committed
-- import run, and when its feature.cutover switch first went on (the old-domain 301s are kept 12 months from then).
-- The flip refuses unless the newest committed run of that system is newer than the freeze tick and is the signed one.
CREATE TABLE cutover_steps (
    source       TEXT PRIMARY KEY CHECK (source IN ('brain', 'cleanus', 'counselor')),
    announced_at TIMESTAMPTZ,
    announced_by UUID,
    frozen_at    TIMESTAMPTZ,
    frozen_by    UUID,
    signed_batch UUID REFERENCES import_batches (id),
    signed_hash  TEXT,
    signed_at    TIMESTAMPTZ,
    signed_by    UUID,
    flipped_at   TIMESTAMPTZ,
    flipped_by   UUID
);
