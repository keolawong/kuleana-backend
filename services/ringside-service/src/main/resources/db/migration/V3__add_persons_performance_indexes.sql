-- V3: Partial composite indexes to accelerate paged person listings and page-scoped event lookups
CREATE INDEX IF NOT EXISTS idx_persons_org_active_name
    ON tournament.persons (org_id, last_name, first_name)
    WHERE is_active = TRUE;

CREATE INDEX IF NOT EXISTS idx_module_competitors_org_person
    ON tournament.module_competitors (org_id, person_id)
    WHERE is_active = TRUE;
