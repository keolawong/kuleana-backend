-- V12: Link registration forms to tournament-service tournaments

ALTER TABLE registration.registration_forms
    ADD COLUMN IF NOT EXISTS tournament_id UUID;

CREATE INDEX IF NOT EXISTS idx_registration_forms_tournament_id
    ON registration.registration_forms (tournament_id);
