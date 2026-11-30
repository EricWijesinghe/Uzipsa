-- Synthetic counselor fixture (no real data). Plain SQL that MySQL 8.4 and PostgreSQL both accept.
CREATE TABLE calls (id BIGINT PRIMARY KEY, caller_number VARCHAR(20), status VARCHAR(20), started_at TIMESTAMP NULL);
CREATE TABLE call_memos (call_id BIGINT PRIMARY KEY, content TEXT);
CREATE TABLE conversion_state (id BIGINT PRIMARY KEY, window_days INT);
INSERT INTO calls VALUES (1, '01000001111', 'ANSWERED', '2026-10-01 09:00:00');
INSERT INTO calls VALUES (2, '01000003333', 'MISSED', '2026-10-02 09:00:00');
INSERT INTO call_memos VALUES (1, '[견적만 문의] 시험 메모');
INSERT INTO conversion_state VALUES (1, 30);
