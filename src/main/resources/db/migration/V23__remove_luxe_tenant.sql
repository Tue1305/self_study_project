-- Safely remove all 'luxe' tenant data from PostgreSQL
DO $$
DECLARE
    tbl text;
    tables_with_tenant_id text[] := ARRAY[
        'appointment_activity_logs',
        'appointment_transactions',
        'appointments',
        'staff_days_off',
        'gift_cards',
        'eod_register_closes',
        'customers',
        'customer',
        'services',
        'showcase_items'
    ];
BEGIN
    FOREACH tbl IN ARRAY tables_with_tenant_id LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('DELETE FROM %I WHERE LOWER(tenant_id) = ''luxe''', tbl);
        END IF;
    END LOOP;

    IF to_regclass('public.users') IS NOT NULL THEN
        DELETE FROM users WHERE LOWER(tenant_id) = 'luxe' OR LOWER(username) = 'admin@luxenailspa.com';
    END IF;

    IF to_regclass('public.tenant_configs') IS NOT NULL THEN
        DELETE FROM tenant_configs WHERE LOWER(tenant_key) = 'luxe';
    END IF;
END $$;
