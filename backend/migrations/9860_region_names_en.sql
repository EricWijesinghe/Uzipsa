-- 서비스 지역 in the console: each region keeps an English name next to its Korean one (the console in English
-- shows it). Additive: a server from before never reads it; NULL shows the Korean name.
ALTER TABLE regions ADD COLUMN name_en TEXT CHECK (name_en IS NULL OR btrim(name_en) <> '');
