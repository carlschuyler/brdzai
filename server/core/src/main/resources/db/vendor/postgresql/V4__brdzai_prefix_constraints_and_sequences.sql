-- Postgres-only (names it chose itself): prefix the constraints (keys, uniques, foreign keys, and
-- on PostgreSQL 18 NOT NULLs; renaming a key or unique renames its index too) and the identity
-- sequences of brdzai's tables. Never Flyway's history table: Flyway holds it locked while this runs.
DO $$
DECLARE r record;
BEGIN
    FOR r IN
        SELECT c.conname, t.relname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = current_schema()
          AND t.relname LIKE 'brdzai\_%' AND t.relname <> 'brdzai_flyway_schema_history'
          AND c.conname NOT LIKE 'brdzai\_%'
    LOOP
        EXECUTE format('ALTER TABLE %I RENAME CONSTRAINT %I TO %I', r.relname, r.conname, 'brdzai_' || r.conname);
    END LOOP;
    FOR r IN
        SELECT DISTINCT s.relname
        FROM pg_class s
        JOIN pg_namespace n ON n.oid = s.relnamespace
        JOIN pg_depend d ON d.objid = s.oid AND d.deptype IN ('a', 'i')
        JOIN pg_class t ON t.oid = d.refobjid
        WHERE s.relkind = 'S' AND n.nspname = current_schema()
          AND t.relname LIKE 'brdzai\_%' AND t.relname <> 'brdzai_flyway_schema_history'
          AND s.relname NOT LIKE 'brdzai\_%'
    LOOP
        EXECUTE format('ALTER SEQUENCE %I RENAME TO %I', r.relname, 'brdzai_' || r.relname);
    END LOOP;
END $$;
