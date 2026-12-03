-- The 우집사 customer app is live on both stores (App Store id6838343157, Google Play kr.co.uzipsa.customer), but the
-- business profile had no store links, so the website showed "곧 출시" with no link and the app's update screen had
-- nowhere to send people. Fill each link only where it is still empty: a link the developer already set is kept,
-- and a database with no business profile yet (a fresh install or a test database) is left alone.
-- No audit_log row: migrations never write one.
SET LOCAL lock_timeout = '5s';
UPDATE settings
   SET value = value
       || CASE WHEN coalesce(value ->> 'app_store_url', '') = ''
               THEN jsonb_build_object('app_store_url', 'https://apps.apple.com/kr/app/id6838343157') ELSE '{}'::jsonb END
       || CASE WHEN coalesce(value ->> 'play_store_url', '') = ''
               THEN jsonb_build_object('play_store_url', 'https://play.google.com/store/apps/details?id=kr.co.uzipsa.customer') ELSE '{}'::jsonb END,
       updated_at = now()
 WHERE key = 'business'
   AND jsonb_typeof(value) = 'object'
   AND (coalesce(value ->> 'app_store_url', '') = '' OR coalesce(value ->> 'play_store_url', '') = '');
