-- V5: Add details_html column to registration_forms for rich-text event/registration details

ALTER TABLE registration.registration_forms
    ADD COLUMN IF NOT EXISTS details_html TEXT;
