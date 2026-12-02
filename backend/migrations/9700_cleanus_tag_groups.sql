-- A busy table makes this file give up after 5 s instead of queueing every read behind it; the migrator retries.
SET LOCAL lock_timeout = '5s';
-- CLEANUS tags have two levels (a group such as "브랜드" holding values). Each value becomes one tags row and tag_group
-- names its group, so the same value name may sit in two groups. Console-made tags keep tag_group NULL and so keep the
-- old one-name rule among themselves. sort orders the imported values (group order first, then value order).
ALTER TABLE tags ADD COLUMN tag_group TEXT CHECK (tag_group IS NULL OR btrim(tag_group) <> '');
ALTER TABLE tags ADD COLUMN sort INT NOT NULL DEFAULT 0;
-- contract: unused since v1.6.5 (no code names tags_name_key or uses ON CONFLICT (name) on tags, and a rollback to 3.5.x
-- keeps one name per console tag through tags_group_name_key below, which treats a NULL group as one group).
ALTER TABLE tags DROP CONSTRAINT tags_name_key;
CREATE UNIQUE INDEX tags_group_name_key ON tags (COALESCE(tag_group, ''), name);
