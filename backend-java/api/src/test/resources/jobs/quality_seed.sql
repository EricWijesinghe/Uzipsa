-- Fixture for QualityJobDbTest (the expected rows are what the Rust quality and quote_close passes wrote for it).
INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb) ON CONFLICT DO NOTHING;
SET session_replication_role = replica;
DELETE FROM notifications; DELETE FROM notification_outbox; DELETE FROM partner_quality; DELETE FROM quotes; DELETE FROM cases;
DELETE FROM reviews; DELETE FROM bookings; DELETE FROM team_members; DELETE FROM partner_prefs; DELETE FROM pros; DELETE FROM users;
SET session_replication_role = DEFAULT;
DELETE FROM settings WHERE key LIKE 'reg.quality%';
UPDATE quality_settings SET warning_below = 75, pause_below = 60 WHERE id = 1;
INSERT INTO users (id, phone, name, locale) VALUES ('00000000-0000-4000-8000-000000000001', '01011110001', '고객', 'ko');
INSERT INTO pros (id, phone, name, team_name, status, fee_bps, locale) VALUES
 ('00000000-0000-4000-8000-000000000011', '01022220001', 'good', 'a', 'verified', 2000, 'ko'),
 ('00000000-0000-4000-8000-000000000012', '01022220002', 'bad', 'b', 'verified', 2000, 'ko'),
 ('00000000-0000-4000-8000-000000000013', '01022220003', 'slip', 'c', 'verified', 2000, 'ko'),
 ('00000000-0000-4000-8000-000000000014', '01022220004', 'lifted', 'd', 'verified', 2000, 'ko'),
 ('00000000-0000-4000-8000-000000000015', '01022220005', 'new', 'e', 'verified', 2000, 'ko');
-- n: booking number; p: pro; d: days from today (KST); s: status; late: minutes after start the check-in came (NULL = none)
WITH v(n, p, d, s, late, rating, kase) AS (VALUES
 (1, 11, -3, 3, -10, 5, NULL), (2, 11, -10, 3, 5, 5, NULL), (3, 11, -40, 3, 0, 4, NULL), (4, 11, -200, 3, 0, 1, NULL),
 (5, 12, -2, 3, 90, 1, 'complaint'), (6, 12, -5, 2, NULL, NULL, 'no_show'), (7, 12, -6, 3, 30, 2, NULL), (8, 12, -7, -1, NULL, NULL, 'no_show'),
 (9, 13, -2, 3, 20, 3, NULL), (10, 13, -4, 3, 0, 4, NULL), (11, 13, -8, 2, NULL, NULL, NULL),
 (12, 14, -2, 3, 120, 1, 'complaint'), (13, 14, -3, 2, NULL, NULL, 'no_show'),
 (14, 11, 2, 1, NULL, NULL, NULL), (15, 12, 0, 2, NULL, NULL, NULL))
INSERT INTO bookings (id, number, user_id, service_code, address, district_code, visit_date, start_hour, minutes, status, pro_id, list_price, paid_amount, checked_in_at, created_at)
SELECT ('00000000-0000-4000-8000-0000000001' || lpad(n::text, 2, '0'))::uuid, 'J-' || n, '00000000-0000-4000-8000-000000000001', 'studio', '{}'::jsonb, '11680',
       (now() AT TIME ZONE 'Asia/Seoul')::date + d, 10, 60, s, ('00000000-0000-4000-8000-0000000000' || p)::uuid, 50000, 50000,
       CASE WHEN late IS NULL THEN NULL ELSE (((now() AT TIME ZONE 'Asia/Seoul')::date + d + interval '10 hours') AT TIME ZONE 'Asia/Seoul') + make_interval(mins => late) END,
       '2026-01-01T00:00:00Z'
FROM v;
INSERT INTO reviews (booking_id, user_id, pro_id, rating, created_at, hidden)
SELECT b.id, b.user_id, b.pro_id, v.rating, now() - make_interval(days => -v.d), v.n = 3
FROM (VALUES (1,5,-3),(2,5,-10),(3,4,-40),(4,1,-200),(5,1,-2),(7,2,-6),(9,3,-2),(10,4,-4),(12,1,-2)) v(n, rating, d)
JOIN bookings b ON b.number = 'J-' || v.n;
INSERT INTO cases (booking_id, kind, source, reporter_role, summary, sla_due_at, created_at)
SELECT b.id, v.kind, 'manual', 'staff', 'x', now(), now() - interval '1 day'
FROM (VALUES (5,'complaint'),(6,'no_show'),(8,'no_show'),(12,'complaint'),(13,'no_show'),(4,'complaint')) v(n, kind) JOIN bookings b ON b.number = 'J-' || v.n;
UPDATE cases SET created_at = now() - interval '120 days' WHERE booking_id = (SELECT id FROM bookings WHERE number = 'J-4');
INSERT INTO partner_quality (pro_id, score, status, lift_pause, inputs) VALUES
 ('00000000-0000-4000-8000-000000000013', 90, 'ok', FALSE, '{}'),
 ('00000000-0000-4000-8000-000000000014', 30, 'overridden_by_owner', TRUE, '{}');
-- quote_close: waiting quotes on a past, a today, a cancelled and a future booking, plus a selected one on a past booking.
INSERT INTO quotes (id, booking_id, pro_id, amount, state) VALUES
 ('00000000-0000-4000-8000-000000000201', (SELECT id FROM bookings WHERE number = 'J-1'), '00000000-0000-4000-8000-000000000012', 1000, 'waiting'),
 ('00000000-0000-4000-8000-000000000202', (SELECT id FROM bookings WHERE number = 'J-15'), '00000000-0000-4000-8000-000000000011', 1000, 'waiting'),
 ('00000000-0000-4000-8000-000000000203', (SELECT id FROM bookings WHERE number = 'J-8'), '00000000-0000-4000-8000-000000000011', 1000, 'waiting'),
 ('00000000-0000-4000-8000-000000000204', (SELECT id FROM bookings WHERE number = 'J-14'), '00000000-0000-4000-8000-000000000012', 1000, 'waiting'),
 ('00000000-0000-4000-8000-000000000205', (SELECT id FROM bookings WHERE number = 'J-2'), '00000000-0000-4000-8000-000000000013', 1000, 'selected');
