-- The seeded move-in/out FAQ answer (0237) said 견적; it shows on the public /c/ pages, where card-payment review allows
-- no quote wording. Only the untouched seed text is replaced, so an owner's own edit stays.
UPDATE content_items
SET body = jsonb_set(body, '{text,ko}',
    to_jsonb('집 구조, 짐 상태, 층수와 엘리베이터 여부에 따라 작업량이 크게 달라져요. 상담으로 정확한 금액을 확인한 뒤 예약금을 결제해요.'::text))
WHERE kind = 'faq'
  AND body->'text'->>'ko' = '집 구조, 짐 상태, 층수와 엘리베이터 여부에 따라 작업량이 크게 달라져요. 상담으로 정확한 견적을 확인한 뒤 예약금을 결제해요.';
