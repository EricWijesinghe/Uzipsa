-- The developer lock is permanent: developer settings are the developer's in code, never a switch. The old switch row
-- (feature.developer_guard) is gone so no screen or hand edit can read it as off.
DELETE FROM settings WHERE key = 'feature.developer_guard';
