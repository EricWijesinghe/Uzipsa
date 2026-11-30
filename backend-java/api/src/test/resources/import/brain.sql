-- Synthetic brain fixture (no real data). Plain SQL that MySQL 8.4 and PostgreSQL both accept.
CREATE TABLE orders (
    id BIGINT PRIMARY KEY, order_number VARCHAR(30), user_id VARCHAR(36), name VARCHAR(50), phone_number VARCHAR(15) NOT NULL,
    address VARCHAR(255), clean_date DATE, clean_time VARCHAR(20), estimate_amount INT, reservation_fee INT NOT NULL, rest_fee INT NOT NULL,
    additional_fee INT, reservation_fee_paid BOOLEAN, rest_fee_paid BOOLEAN, settlement BOOLEAN NOT NULL, settlement_status VARCHAR(20),
    counselor_notes VARCHAR(300), other_requirements VARCHAR(255), customer_house_size INT, counselor_house_size INT,
    assigned_team_leader_id VARCHAR(36), house_type VARCHAR(10), created_at TIMESTAMP NULL, deleted_at TIMESTAMP NULL
);
CREATE TABLE users (id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(50), role VARCHAR(20), name VARCHAR(50), hashed_password VARCHAR(100), phone_number VARCHAR(15));
CREATE TABLE ip_consultation_limits_weekly (id BIGINT PRIMARY KEY, ip VARCHAR(45));
INSERT INTO orders VALUES (1, 'B-0001', NULL, '시험일', '010-0000-1111', '시험시 시험로 1', '2026-10-05', 'MORNING', 300000, 50000, 250000, 0, TRUE, TRUE, TRUE, 'PAID', '시험 메모', NULL, 30, 30, 'L1', 'OLD', '2026-09-20 10:00:00', NULL);
INSERT INTO orders VALUES (2, 'B-0002', NULL, '시험이', '01000002222', '시험시 시험로 2', NULL, 'AFTERNOON', 200000, 50000, 150000, 0, TRUE, FALSE, FALSE, 'PENDING', NULL, '창문 위주', NULL, 24, 'L1', 'NEW', '2026-09-21 11:00:00', NULL);
INSERT INTO orders VALUES (3, 'B-0003', NULL, '시험일', '01000001111', '시험시 시험로 1', '2026-11-02', 'REGARDLESS', 250000, 50000, 200000, 0, FALSE, FALSE, FALSE, NULL, NULL, NULL, 30, 30, NULL, 'OLD', '2026-10-25 09:00:00', NULL);
INSERT INTO orders VALUES (4, 'B-0004', NULL, '시험사', 'none', '시험시 시험로 4', '2026-10-12', 'MORNING', 150000, 50000, 100000, 0, FALSE, FALSE, FALSE, NULL, NULL, NULL, 18, 18, NULL, 'OLD', '2026-10-01 09:00:00', NULL);
INSERT INTO orders VALUES (5, 'B-0005', NULL, '시험오', '01000005555', '시험시 시험로 5', '2026-10-10', 'MORNING', 100000, 50000, 50000, 0, TRUE, FALSE, FALSE, 'CANCELLED', NULL, NULL, 12, 12, NULL, 'OLD', '2026-09-28 09:00:00', '2026-10-01 09:00:00');
INSERT INTO users VALUES ('L1', 'leader1', 'TEAM_LEADER', '팀장시험', 'x', '01000009001');
INSERT INTO users VALUES ('W1', 'worker1', 'WORKER', '작업자시험', 'x', '01000009002');
INSERT INTO ip_consultation_limits_weekly VALUES (1, '192.0.2.1');
