-- Website price cards for the on-site estimate services (입주, 이사, 집 전체), listed again since the Toss review rollback.
-- 9913 gave only the eight fixed-price services their card text; these three showed the generic name. Same rule:
-- rows that already carry their own text keep it. New installs get the same text from the seed (Seed.SERVICE_TEXTS).
UPDATE services s SET content = jsonb_build_object('name', v.name::jsonb, 'desc', v.descr::jsonb) || s.content
FROM (VALUES
    ('move_out', '{"ko": "이사", "en": "Move-out"}', '{"ko": "이사 나가기 전, 짐을 뺀 집을 전문 청소팀이 장비를 가지고 방문해 청소해요.", "en": "Before you move out, a pro team brings equipment and cleans the empty home."}'),
    ('move_in', '{"ko": "입주", "en": "Move-in"}', '{"ko": "새 집에 들어가기 전, 전문 청소팀이 장비를 가지고 방문해 실내를 청소해요.", "en": "Before you move in, a pro team brings equipment and cleans the new home."}'),
    ('whole_home', '{"ko": "집 전체", "en": "Whole home"}', '{"ko": "살고 있는 집을 방·욕실·주방까지 구석구석 깊이 청소해요. 집 크기에 따라 바로 견적을 드려요.", "en": "A deep clean of the whole home you live in, rooms, bathrooms and kitchen. Instant quote by home size."}')
) AS v (code, name, descr)
WHERE s.code = v.code AND (s.content->'name' IS NULL OR s.content->'desc' IS NULL);
