-- V28__Unique_Active_Checkin_Session_Username.sql
-- Deduplicate any existing active_checkin_session rows by username and enforce uniqueness.

DELETE FROM asset.active_checkin_session a
USING asset.active_checkin_session b
WHERE a.username = b.username
  AND (
    a.last_heartbeat_at < b.last_heartbeat_at
    OR (a.last_heartbeat_at = b.last_heartbeat_at AND a.session_id::text < b.session_id::text)
  );

DROP INDEX IF EXISTS asset.idx_active_checkin_session_username;

CREATE UNIQUE INDEX IF NOT EXISTS uq_active_checkin_session_username
    ON asset.active_checkin_session(username);
