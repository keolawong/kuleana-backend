-- V4: Partial composite index to accelerate paged bracket listings by tournament and org
CREATE INDEX IF NOT EXISTS idx_division_runs_tourn_org_active_seq
    ON tournament.division_runs (tournament_id, org_id, sequence_order, name)
    WHERE is_active = TRUE;
