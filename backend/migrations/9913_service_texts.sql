-- Website price cards read their title and description from the console's service data (content.name, content.desc),
-- no longer from a file baked into the website. Rows that already carry their own text keep it; only missing keys are
-- filled. New installs get the same text from the seed (Seed.SERVICE_TEXTS).
UPDATE services s SET content = jsonb_build_object('name', v.name::jsonb, 'desc', v.descr::jsonb) || s.content
FROM (VALUES
    ('studio', '{"ko": "원룸", "en": "Studio"}', '{"ko": "방 1개, 화장실 1개인 10평 이하 원룸을 2시간 동안 꼼꼼하게 청소해요.", "en": "A 2-hour clean of a studio up to 10 pyeong: one room and one bathroom."}'),
    ('bathroom', '{"ko": "화장실", "en": "Bathroom"}', '{"ko": "선반, 수전, 세면대와 변기의 안팎을 청소하고 바닥 물기까지 정리해요.", "en": "Shelves, taps, basin and toilet inside and out, finished with a dry floor."}'),
    ('kitchen', '{"ko": "주방", "en": "Kitchen"}', '{"ko": "싱크대, 가스레인지, 후드 겉면, 상판을 중심으로 주방을 집중 청소해요.", "en": "Focused kitchen clean: sink, stove, hood exterior and counters."}'),
    ('window', '{"ko": "창문", "en": "Window"}', '{"ko": "창문 안팎을 창 크기별 개수대로 청소해요", "en": "Inside and outside of windows, priced per window size"}'),
    ('mattress', '{"ko": "매트리스", "en": "Mattress"}', '{"ko": "전문 장비로 먼지, 진드기, 얼룩을 흡입하고 스팀으로 살균 세척해요.", "en": "Pro equipment extracts dust, mites and stains, then steam-sanitises."}'),
    ('aircon', '{"ko": "에어컨", "en": "Aircon"}', '{"ko": "분해 후 열교환기, 송풍팬, 필터를 고압 세척하고 살균으로 마무리해요.", "en": "Disassembled, then coil, fan and filter pressure-washed and sanitised."}'),
    ('sofa', '{"ko": "소파", "en": "Sofa"}', '{"ko": "소재에 맞는 세제로 오염을 분해하고 습식 추출 방식으로 세척해요.", "en": "Fabric-matched cleaner breaks down dirt, then wet extraction lifts it out."}'),
    ('disinfection', '{"ko": "방역·소독", "en": "Disinfection"}', '{"ko": "필요한 방역과 소독을 골라 주세요", "en": "Choose the pest control and disinfection you need"}')
) AS v (code, name, descr)
WHERE s.code = v.code AND (s.content->'name' IS NULL OR s.content->'desc' IS NULL);
