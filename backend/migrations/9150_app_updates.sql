-- OTA updates for the Expo apps (M1.5, routes AppUpdateRoutes). CI signs each manifest and its rollBackToEmbedded
-- directive; they are stored and served as the exact signed text. One live update per platform, runtime version and
-- channel; the newest live or rolled-back one is what apps are told. Staff ids carry no foreign key, like audit_log.
CREATE TABLE app_updates (
    id                 UUID PRIMARY KEY,
    platform           TEXT NOT NULL CHECK (platform IN ('ios', 'android')),
    runtime_version    TEXT NOT NULL,
    channel            TEXT NOT NULL,
    commit_time        TIMESTAMPTZ NOT NULL,
    manifest           TEXT NOT NULL,
    manifest_signature TEXT NOT NULL,
    rollback           TEXT NOT NULL,
    rollback_signature TEXT NOT NULL,
    state              TEXT NOT NULL DEFAULT 'staged' CHECK (state IN ('staged', 'live', 'superseded', 'rolled_back')),
    uploaded_by        UUID NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at       TIMESTAMPTZ,
    rolled_back_at     TIMESTAMPTZ
);
CREATE UNIQUE INDEX app_updates_one_live ON app_updates (platform, runtime_version, channel) WHERE state = 'live';
CREATE INDEX app_updates_served_idx ON app_updates (platform, runtime_version, channel, commit_time DESC) WHERE state <> 'staged';

-- Update files by content hash (base64url SHA-256), shared across updates. Kept after their updates are superseded:
-- an app may still be downloading them.
CREATE TABLE app_update_assets (
    hash         TEXT PRIMARY KEY,
    content_type TEXT NOT NULL,
    bytes        BYTEA NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
