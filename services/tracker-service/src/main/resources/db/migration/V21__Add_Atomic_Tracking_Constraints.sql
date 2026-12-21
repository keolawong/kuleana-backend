-- V21__Add_Atomic_Tracking_Constraints.sql
-- Add landing_zone_id idempotency key and unique parent external_id constraint on tracker.flow_tracking.

ALTER TABLE tracker.flow_tracking
    ADD COLUMN IF NOT EXISTS landing_zone_id UUID;

CREATE UNIQUE INDEX IF NOT EXISTS uq_flow_tracking_landing_zone_id
    ON tracker.flow_tracking(landing_zone_id)
    WHERE landing_zone_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_flow_tracking_parent_external_id
    ON tracker.flow_tracking(external_id)
    WHERE parent_id IS NULL AND external_id IS NOT NULL;
