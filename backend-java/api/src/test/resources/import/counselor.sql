-- Synthetic counselor fixture (no real data): the tables of counselor Flyway V1-V16 in their final shape, with made-up
-- rows (test names, 0000 numbers). Plain SQL that MySQL 8.4 and PostgreSQL both accept (ENUMs as VARCHAR, TINYINT(1) as
-- BOOLEAN, DATETIME(6) as TIMESTAMP). Columns the import must never read (passwords, tokens) are filled with dummies.
CREATE TABLE users (
    id BIGINT PRIMARY KEY, login_id VARCHAR(50) NOT NULL, password_hash VARCHAR(255) NOT NULL, name VARCHAR(50) NOT NULL, role VARCHAR(10) NOT NULL,
    status VARCHAR(10) NOT NULL, approved_by BIGINT, approved_at TIMESTAMP NULL, created_at TIMESTAMP NOT NULL, updated_at TIMESTAMP NOT NULL
);
CREATE TABLE refresh_tokens (
    id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, token_hash CHAR(64) NOT NULL, expires_at TIMESTAMP NOT NULL, revoked_at TIMESTAMP NULL,
    revoked_reason VARCHAR(20), created_at TIMESTAMP NOT NULL
);
CREATE TABLE user_mobile_numbers (id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, number VARCHAR(20) NOT NULL, created_at TIMESTAMP NOT NULL);
CREATE TABLE brands (id BIGINT PRIMARY KEY, name VARCHAR(100) NOT NULL, is_active BOOLEAN NOT NULL, created_at TIMESTAMP NOT NULL);
CREATE TABLE inflow_sources (id BIGINT PRIMARY KEY, name VARCHAR(50) NOT NULL, is_active BOOLEAN NOT NULL, created_at TIMESTAMP NOT NULL);
CREATE TABLE regions (id BIGINT PRIMARY KEY, name VARCHAR(30) NOT NULL, sort_order INT NOT NULL, is_active BOOLEAN NOT NULL);
CREATE TABLE quick_tags (id BIGINT PRIMARY KEY, name VARCHAR(20) NOT NULL, sort_order INT NOT NULL);
CREATE TABLE price_adjustments (id BIGINT PRIMARY KEY, kind VARCHAR(20) NOT NULL, code VARCHAR(30) NOT NULL, multiplier DECIMAL(5, 3) NOT NULL);
CREATE TABLE phones (
    id BIGINT PRIMARY KEY, number_070 VARCHAR(20) NOT NULL, exten VARCHAR(10), label VARCHAR(50) NOT NULL, assigned_user_id BIGINT,
    centrex_pass_enc VARCHAR(255) NOT NULL, callback_token VARCHAR(64) NOT NULL, callback_registered_at TIMESTAMP NULL, centrex_failure VARCHAR(40),
    centrex_failed_at TIMESTAMP NULL, program_first_connected_at TIMESTAMP NULL, program_connected_at TIMESTAMP NULL, program_seen_at TIMESTAMP NULL,
    is_active BOOLEAN NOT NULL
);
CREATE TABLE virtual_numbers (
    id BIGINT PRIMARY KEY, number VARCHAR(20) NOT NULL, brand_id BIGINT, region_id BIGINT, district VARCHAR(30), inflow_source_id BIGINT,
    memo VARCHAR(255), delphicom_forward_number VARCHAR(20), delphicom_synced_at TIMESTAMP NULL, delphicom_missing_at TIMESTAMP NULL,
    is_active BOOLEAN NOT NULL
);
CREATE TABLE price_policies (id BIGINT PRIMARY KEY, brand_id BIGINT NOT NULL, region_id BIGINT NOT NULL, inflow_source_id BIGINT, price_per_pyeong INT NOT NULL);
CREATE TABLE price_tiers (id BIGINT PRIMARY KEY, price_policy_id BIGINT NOT NULL, max_pyeong INT, multiplier DECIMAL(5, 3) NOT NULL, sort_order INT NOT NULL);
CREATE TABLE calls (
    id BIGINT PRIMARY KEY, caller_number VARCHAR(20), virtual_number VARCHAR(20), brand_id BIGINT, brand_name VARCHAR(100), brand_source VARCHAR(10),
    region_id BIGINT, region_name VARCHAR(30), district VARCHAR(30), inflow_source_id BIGINT, inflow_source_name VARCHAR(50), status VARCHAR(10) NOT NULL,
    started_at TIMESTAMP NOT NULL, connected_at TIMESTAMP NULL, ended_at TIMESTAMP NULL, in_duration_sec INT, out_duration_sec INT, closed_from VARCHAR(4),
    end_cause VARCHAR(10), answered_phone_id BIGINT, answered_by_user_id BIGINT, answered_by_source VARCHAR(10), answered_via VARCHAR(10),
    inbound_checked_at TIMESTAMP NULL, inbound_time TIMESTAMP NULL, program_answered_at TIMESTAMP NULL, picked_up BOOLEAN NOT NULL,
    last_signal_at TIMESTAMP NULL, delphicom_callid VARCHAR(38), delphicom_seq VARCHAR(38), created_at TIMESTAMP NOT NULL
);
CREATE TABLE call_rings (id BIGINT PRIMARY KEY, call_id BIGINT NOT NULL, phone_id BIGINT NOT NULL, user_id BIGINT, rang_at TIMESTAMP NOT NULL);
CREATE TABLE call_memos (call_id BIGINT PRIMARY KEY, content TEXT NOT NULL, updated_by BIGINT NOT NULL, created_at TIMESTAMP NOT NULL, updated_at TIMESTAMP NOT NULL);
CREATE TABLE call_events (
    id BIGINT PRIMARY KEY, source VARCHAR(20) NOT NULL, received_at TIMESTAMP NOT NULL, remote_ip VARCHAR(45), raw TEXT NOT NULL, caller_number VARCHAR(20),
    phone_id BIGINT, call_id BIGINT, result VARCHAR(10) NOT NULL, error VARCHAR(500)
);
CREATE TABLE recordings (id BIGINT PRIMARY KEY, call_id BIGINT NOT NULL, phone_id BIGINT NOT NULL, file_name VARCHAR(255) NOT NULL, reported_at TIMESTAMP NOT NULL);
CREATE TABLE cleanus_members (id BIGINT PRIMARY KEY, uuid CHAR(36) NOT NULL, name VARCHAR(100), user_id BIGINT);
CREATE TABLE cleanus_orders (
    id BIGINT PRIMARY KEY, uuid CHAR(36) NOT NULL, version BIGINT NOT NULL, phone_hash CHAR(64), status VARCHAR(30) NOT NULL, ordered_at TIMESTAMP NOT NULL,
    quote_amount BIGINT, created_by_member_id BIGINT
);
CREATE TABLE cleanus_order_events (id BIGINT PRIMARY KEY, event_id CHAR(36) NOT NULL, event_type VARCHAR(30) NOT NULL, order_uuid CHAR(36) NOT NULL);
CREATE TABLE caller_keys (caller_number VARCHAR(20) PRIMARY KEY, customer_key VARCHAR(20) NOT NULL, phone_hash CHAR(64));
CREATE TABLE inquiries (id BIGINT PRIMARY KEY, customer_key VARCHAR(20) NOT NULL, first_call_id BIGINT NOT NULL, call_count INT NOT NULL);
CREATE TABLE conversion_state (id BIGINT PRIMARY KEY, window_days INT NOT NULL, secret_fingerprint CHAR(64));

INSERT INTO users VALUES (1, 'agent01', 'not-a-real-hash', '시험상담사A', 'AGENT', 'ACTIVE', NULL, NULL, '2026-09-01 09:00:00', '2026-09-01 09:00:00');
INSERT INTO users VALUES (2, 'agent02', 'not-a-real-hash', '시험상담사B', 'AGENT', 'ACTIVE', NULL, NULL, '2026-09-01 09:00:00', '2026-09-01 09:00:00');
INSERT INTO users VALUES (3, 'admin01', 'not-a-real-hash', '시험관리자', 'ADMIN', 'ACTIVE', NULL, NULL, '2026-09-01 09:00:00', '2026-09-01 09:00:00');
INSERT INTO refresh_tokens VALUES (1, 1, 'aa', '2026-12-31 00:00:00', NULL, NULL, '2026-10-01 09:00:00');
INSERT INTO user_mobile_numbers VALUES (1, 1, '01000000001', '2026-09-01 09:00:00');
INSERT INTO brands VALUES (1, '시험브랜드', TRUE, '2026-09-01 09:00:00');
INSERT INTO brands VALUES (2, '옛시험브랜드', FALSE, '2026-09-01 09:00:00');
INSERT INTO inflow_sources VALUES (1, '시험블로그', TRUE, '2026-09-01 09:00:00');
INSERT INTO regions VALUES (1, '시험시', 1, TRUE);
INSERT INTO regions VALUES (2, '시험군', 2, TRUE);
INSERT INTO quick_tags VALUES (1, '견적만 문의', 1);
INSERT INTO quick_tags VALUES (2, '시험 태그', 7);
INSERT INTO price_adjustments VALUES (1, 'CONDITION', 'OCCUPIED', 1.200);
INSERT INTO price_adjustments VALUES (2, 'HOUSING_TYPE', 'VILLA', 1.050);
INSERT INTO phones VALUES (1, '070-0000-0001', '101', '1번 자리', 1, 'dummy-not-a-password', 'dummy-token-1', NULL, NULL, NULL, NULL, NULL, NULL, TRUE);
INSERT INTO phones VALUES (2, '07000000002', NULL, '2번 자리', NULL, 'dummy-not-a-password', 'dummy-token-2', NULL, NULL, NULL, NULL, NULL, NULL, TRUE);
INSERT INTO phones VALUES (3, 'not-a-number', NULL, '고장', NULL, 'dummy-not-a-password', 'dummy-token-3', NULL, NULL, NULL, NULL, NULL, NULL, FALSE);
INSERT INTO virtual_numbers VALUES (1, '05000000001', 1, 1, '시험동', 1, '시험 광고', NULL, NULL, NULL, TRUE);
INSERT INTO virtual_numbers VALUES (2, '05000000002', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, TRUE);
INSERT INTO price_policies VALUES (1, 1, 1, NULL, 30000);
INSERT INTO price_policies VALUES (2, 1, 2, 1, 35000);
INSERT INTO price_tiers VALUES (1, 1, 20, 1.000, 1);
INSERT INTO price_tiers VALUES (2, 1, NULL, 1.100, 2);
INSERT INTO price_tiers VALUES (3, 2, NULL, 1.000, 1);
INSERT INTO calls VALUES (1, '010-0000-1111', '05000000001', 1, '시험브랜드', 'AUTO', 1, '시험시', '시험동', 1, '시험블로그', 'ANSWERED',
    '2026-10-01 09:00:00', '2026-10-01 09:00:05', '2026-10-01 09:03:00', 180, 175, 'IN', '16', 1, 1, 'AUTO', 'KEYPHONE', NULL, NULL,
    '2026-10-01 09:00:05', FALSE, '2026-10-01 09:03:00', 'cid-0001', 'seq-0001', '2026-10-01 09:00:00');
INSERT INTO calls VALUES (2, '+82 10-0000-2222', '05000000002', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 'ANSWERED',
    '2026-10-02 10:00:00', '2026-10-02 10:00:09', '2026-10-02 10:01:00', 60, 51, 'OUT', '16', NULL, 2, 'MANUAL', 'MOBILE', NULL, NULL,
    NULL, FALSE, '2026-10-02 10:01:00', 'cid-0002', 'seq-0002', '2026-10-02 10:00:00');
INSERT INTO calls VALUES (3, NULL, '05000000001', 1, '시험브랜드', 'AUTO', 1, '시험시', NULL, 1, '시험블로그', 'RINGING',
    '2026-10-03 11:00:00', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, FALSE, '2026-10-03 11:00:00', 'cid-0003', NULL,
    '2026-10-03 11:00:00');
INSERT INTO calls VALUES (4, '01000004444', '05000000001', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 'MISSED',
    '2026-10-04 12:00:00', NULL, '2026-10-04 12:00:30', NULL, NULL, 'IN', '17', NULL, NULL, NULL, NULL, NULL, NULL, NULL, FALSE, NULL, 'cid-live', NULL,
    '2026-10-04 12:00:00');
INSERT INTO call_rings VALUES (1, 1, 1, 1, '2026-10-01 09:00:01');
INSERT INTO call_rings VALUES (2, 1, 2, NULL, '2026-10-01 09:00:03');
INSERT INTO call_rings VALUES (3, 4, 1, 1, '2026-10-04 12:00:01');
INSERT INTO call_memos VALUES (1, '[견적만 문의] 시험 메모', 1, '2026-10-01 09:04:00', '2026-10-01 09:05:00');
INSERT INTO call_memos VALUES (2, REPEAT('가', 2001), 2, '2026-10-02 10:02:00', '2026-10-02 10:02:00');
INSERT INTO call_events VALUES (1, 'CENTREX_RING', '2026-10-01 09:00:01', '127.0.0.1', 'dummy raw', '01000001111', 1, 1, 'PROCESSED', NULL);
INSERT INTO recordings VALUES (1, 1, 1, 'C:/rec/20261001-0900.wav', '2026-10-01 09:04:00');
INSERT INTO recordings VALUES (2, 1, 1, 'D:/copy/20261001-0900.wav', '2026-10-01 09:04:30');
INSERT INTO recordings VALUES (3, 2, 1, 'C:/rec/', '2026-10-02 10:02:00');
INSERT INTO cleanus_members VALUES (1, '00000000-0000-4000-8000-000000000101', '시험멤버', 1);
INSERT INTO cleanus_orders VALUES (1, '00000000-0000-4000-8000-000000000201', 1, NULL, 'RECEIVED', '2026-10-01 10:00:00', 300000, 1);
INSERT INTO cleanus_order_events VALUES (1, '00000000-0000-4000-8000-000000000301', 'ORDER_CREATED', '00000000-0000-4000-8000-000000000201');
INSERT INTO caller_keys VALUES ('01000001111', '01000001111', NULL);
INSERT INTO inquiries VALUES (1, '01000001111', 1, 1);
INSERT INTO conversion_state VALUES (1, 30, NULL);
