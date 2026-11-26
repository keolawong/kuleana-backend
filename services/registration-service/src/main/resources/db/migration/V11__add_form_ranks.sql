-- V11: Add ranks_json to registration_forms (tournament-level master rank progression ladder)

ALTER TABLE registration.registration_forms
    ADD COLUMN IF NOT EXISTS ranks_json JSONB NOT NULL DEFAULT '[]'::jsonb;
