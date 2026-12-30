-- V7__enable_wave2_plus_sub_apps.sql
-- Release Wave 2–4 sub-apps (assets, intake, ringside) and enable them for all existing organizations.

UPDATE auth.sub_apps
SET is_released = true,
    updated_at = timezone('UTC', now())
WHERE code IN ('assets', 'intake', 'ringside');

INSERT INTO auth.org_sub_apps (org_id, sub_app_id, is_enabled)
SELECT o.id, sa.id, true
FROM auth.organizations o
CROSS JOIN auth.sub_apps sa
WHERE sa.code IN ('assets', 'intake', 'ringside')
ON CONFLICT (org_id, sub_app_id)
DO UPDATE SET is_enabled = true, updated_at = timezone('UTC', now());
