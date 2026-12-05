-- no-transaction
-- The console home counts new customers per Seoul day (dashboard_home.rs, DashboardHome.SQL): users by created_at.
-- One CREATE INDEX CONCURRENTLY per file (see 0043). Failed run: DROP INDEX CONCURRENTLY IF EXISTS, restart.
CREATE INDEX CONCURRENTLY IF NOT EXISTS users_created_idx ON users (created_at);
