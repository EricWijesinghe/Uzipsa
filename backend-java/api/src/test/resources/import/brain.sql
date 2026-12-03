-- Synthetic brain fixture (no real data). Plain SQL that MySQL 8.4 and PostgreSQL both accept.
CREATE TABLE orders (
    id BIGINT PRIMARY KEY, order_number VARCHAR(30), user_id VARCHAR(36), name VARCHAR(50), phone_number VARCHAR(15) NOT NULL,
    address VARCHAR(255), clean_date DATE, clean_time VARCHAR(20), estimate_amount INT, reservation_fee INT NOT NULL, rest_fee INT NOT NULL,
    additional_fee INT, reservation_fee_paid BOOLEAN, rest_fee_paid BOOLEAN, settlement BOOLEAN NOT NULL, settlement_status VARCHAR(20),
    counselor_notes VARCHAR(300), other_requirements VARCHAR(255), customer_house_size INT, counselor_house_size INT,
    assigned_team_leader_id VARCHAR(36), house_type VARCHAR(10), created_at TIMESTAMP NULL, deleted_at TIMESTAMP NULL, is_completed BOOLEAN
);
CREATE TABLE users (id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(50), role VARCHAR(20), name VARCHAR(50), hashed_password VARCHAR(100), phone_number VARCHAR(15));
CREATE TABLE ip_consultation_limits_weekly (id BIGINT PRIMARY KEY, ip VARCHAR(45));
CREATE TABLE space_types (id INT PRIMARY KEY, name VARCHAR(50) NOT NULL);
CREATE TABLE cleaning_types (id INT PRIMARY KEY, name VARCHAR(50) NOT NULL);
CREATE TABLE regions (id INT PRIMARY KEY, name VARCHAR(50) NOT NULL);
CREATE TABLE pricing_policies (
    id INT PRIMARY KEY, space_type_id INT NOT NULL, cleaning_type_id INT NOT NULL, region_id INT NOT NULL, min_area INT NOT NULL,
    max_area INT NOT NULL, price_per_area INT NOT NULL
);
CREATE TABLE additional_options (id INT PRIMARY KEY, name VARCHAR(100) NOT NULL, price INT NOT NULL, is_active BOOLEAN);
CREATE TABLE wallets (id INT PRIMARY KEY, user_id VARCHAR(36), prev_balance BIGINT, balance BIGINT);
CREATE TABLE transaction_history (
    id BIGINT PRIMARY KEY, user_id VARCHAR(36), change_amount DOUBLE PRECISION NOT NULL, balance_after DOUBLE PRECISION NOT NULL,
    transaction_type VARCHAR(20) NOT NULL, description VARCHAR(255), created_at TIMESTAMP NULL
);
CREATE TABLE settlement_requests (
    id BIGINT PRIMARY KEY, user_id VARCHAR(36), amount DOUBLE PRECISION NOT NULL, rest_of_balance DOUBLE PRECISION NOT NULL,
    account_number VARCHAR(30), status VARCHAR(20), requested_at TIMESTAMP NULL, processed_at TIMESTAMP NULL
);
CREATE TABLE drive_files (
    file_id VARCHAR(100) PRIMARY KEY, folder_name VARCHAR(100), sub_folder VARCHAR(20), file_name VARCHAR(200), mime_type VARCHAR(50),
    created_time TIMESTAMP NULL
);
INSERT INTO orders VALUES (1, 'B-0001', NULL, '시험일', '010-0000-1111', '시험시 시험로 1', '2026-10-05', 'MORNING', 300000, 50000, 250000, 0, TRUE, TRUE, TRUE, 'PAID', '시험 메모', NULL, 30, 30, 'L1', 'OLD', '2026-09-20 10:00:00', NULL, TRUE);
INSERT INTO orders VALUES (2, 'B-0002', NULL, '시험이', '01000002222', '시험시 시험로 2', NULL, 'AFTERNOON', 200000, 50000, 150000, 0, TRUE, FALSE, FALSE, 'PENDING', NULL, '창문 위주', NULL, 24, 'L1', 'NEW', '2026-09-21 11:00:00', NULL, TRUE);
INSERT INTO orders VALUES (3, 'B-0003', NULL, '시험일', '01000001111', '시험시 시험로 1', '2026-11-02', 'REGARDLESS', 250000, 50000, 200000, 0, FALSE, FALSE, FALSE, NULL, NULL, NULL, 30, 30, NULL, 'OLD', '2026-10-25 09:00:00', NULL, FALSE);
INSERT INTO orders VALUES (4, 'B-0004', NULL, '시험사', 'none', '시험시 시험로 4', '2026-10-12', 'MORNING', 150000, 50000, 100000, 0, FALSE, FALSE, FALSE, NULL, NULL, NULL, 18, 18, NULL, 'OLD', '2026-10-01 09:00:00', NULL, FALSE);
INSERT INTO orders VALUES (5, 'B-0005', NULL, '시험오', '01000005555', '시험시 시험로 5', '2026-10-10', 'MORNING', 100000, 50000, 50000, 0, TRUE, FALSE, FALSE, 'CANCELLED', NULL, NULL, 12, 12, NULL, 'OLD', '2026-09-28 09:00:00', '2026-10-01 09:00:00', FALSE);
INSERT INTO users VALUES ('L1', 'leader1', 'TEAM_LEADER', '팀장시험', 'x', '01000009001');
INSERT INTO users VALUES ('W1', 'worker1', 'WORKER', '작업자시험', 'x', '01000009002');
INSERT INTO users VALUES ('W2', 'worker2', 'WORKER', '작업자시험둘', 'x', '01000009003');
INSERT INTO ip_consultation_limits_weekly VALUES (1, '192.0.2.1');
INSERT INTO space_types VALUES (1, '아파트');
INSERT INTO space_types VALUES (2, '빌라');
INSERT INTO cleaning_types VALUES (1, '입주청소');
INSERT INTO regions VALUES (1, '시험구');
INSERT INTO regions VALUES (2, '시험동');
INSERT INTO pricing_policies VALUES (1, 1, 1, 1, 0, 20, 15000);
INSERT INTO pricing_policies VALUES (2, 1, 1, 1, 20, 30, 14000);
INSERT INTO pricing_policies VALUES (3, 1, 1, 1, 30, 60, 13000);
INSERT INTO pricing_policies VALUES (4, 2, 1, 1, 10, 40, 20000);
INSERT INTO pricing_policies VALUES (5, 1, 1, 2, 0, 20, 15000);
INSERT INTO pricing_policies VALUES (6, 1, 1, 2, 20, 40, 14000);
INSERT INTO additional_options VALUES (1, '베란다 청소', 30000, TRUE);
INSERT INTO additional_options VALUES (2, ' ', 1000, TRUE);
INSERT INTO additional_options VALUES (3, '새집증후군', 50000, FALSE);
INSERT INTO wallets VALUES (1, 'W1', 0, 100000);
INSERT INTO wallets VALUES (2, 'W2', 50000, 0);
INSERT INTO transaction_history VALUES (1, 'W1', 120000, 120000, 'deposit', '일당', '2026-10-05 23:00:00');
INSERT INTO transaction_history VALUES (2, 'W1', 20000, 100000, 'withdrawal', '정산 요청', '2026-10-06 09:00:00');
INSERT INTO transaction_history VALUES (3, 'W2', 60000, 60000, 'deposit', '일당', '2026-10-05 23:00:00');
INSERT INTO transaction_history VALUES (4, 'W2', 50000, 10000, 'withdrawal', '정산 요청', '2026-10-06 09:00:00');
INSERT INTO settlement_requests VALUES (1, 'W1', 20000, 100000, '000000000000', 'pending', '2026-10-06 09:00:00', NULL);
INSERT INTO settlement_requests VALUES (2, 'W2', 50000, 10000, '000000000000', 'rejected', '2026-10-06 09:00:00', '2026-10-07 09:00:00');
INSERT INTO drive_files VALUES ('fileA1', '20261005_시험시_시험로_1', 'before', 'a1.jpg', 'image/jpeg', '2026-10-05 01:00:00');
INSERT INTO drive_files VALUES ('fileA2', '20261005_시험시_시험로_1', 'AFTER', 'a2.jpg', 'image/jpeg', '2026-10-05 05:00:00');
INSERT INTO drive_files VALUES ('fileA3', '20261005_시험시_시험로_1', 'other', 'a3.jpg', 'image/jpeg', '2026-10-05 05:00:00');
INSERT INTO drive_files VALUES ('fileX1', '20990101_없는곳', 'before', 'x1.jpg', 'image/jpeg', '2026-10-05 05:00:00');
