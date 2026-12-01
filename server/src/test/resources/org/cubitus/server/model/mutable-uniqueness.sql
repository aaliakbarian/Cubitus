\set VERBOSITY verbose
-- Execute the real V001-V006 migrations before this probe; use only its disposable database.
CREATE FUNCTION probe_id(text) RETURNS uuid LANGUAGE sql IMMUTABLE AS 'SELECT md5($1)::uuid';
BEGIN;
INSERT INTO cubitus_database (id, assl_id, name) VALUES (probe_id('db'), 'db', 'Probe');
INSERT INTO cubitus_datasource (id, database_id, assl_id, name, jdbc_url, driver_class)
VALUES (probe_id('source'), probe_id('db'), 'source', 'Source', 'jdbc:postgresql://unused/probe', 'org.postgresql.Driver');
INSERT INTO cubitus_datasource_credential
    (database_id, datasource_id, credential_type, algorithm, format_version, key_version, ciphertext, nonce, tag)
VALUES (probe_id('db'), probe_id('source'), 'PASSWORD', 'AES/GCM/NoPadding', 1, 1,
    decode('00', 'hex'), decode(repeat('00', 12), 'hex'), decode(repeat('00', 16), 'hex'));
INSERT INTO cubitus_dsv (id, database_id, assl_id, name, datasource_id)
VALUES (probe_id('dsv'), probe_id('db'), 'dsv', 'DSV', probe_id('source'));
INSERT INTO cubitus_dsv_relation (id, database_id, dsv_id, datasource_id, assl_id, relation_type, relation_name, alias)
VALUES (probe_id('relation'), probe_id('db'), probe_id('dsv'), probe_id('source'), 'relation', 'TABLE', 'physical', 'p');
INSERT INTO cubitus_dsv_column VALUES (probe_id('db'), probe_id('dsv'), probe_id('relation'), 'id');
INSERT INTO cubitus_dimension (id, database_id, assl_id, name, dsv_id, relation_id, key_column)
SELECT probe_id('dimension-' || n), probe_id('db'), n, upper(n), probe_id('dsv'), probe_id('relation'), 'id'
FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_dimension_attribute (id, database_id, dimension_id, assl_id, name, dsv_id, relation_id, key_column, data_type)
SELECT probe_id('attribute-' || n), probe_id('db'), probe_id('dimension-a'), n, upper(n), probe_id('dsv'), probe_id('relation'), 'id', 'Integer'
FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_hierarchy (id, database_id, dimension_id, assl_id, name, has_all)
SELECT probe_id('hierarchy-' || n), probe_id('db'), probe_id('dimension-a'), n, upper(n), true
FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_level (id, database_id, dimension_id, hierarchy_id, assl_id, name, attribute_id, ordinal)
SELECT probe_id('level-' || n), probe_id('db'), probe_id('dimension-a'), probe_id('hierarchy-a'), n, upper(n), probe_id('attribute-' || n), ordinal
FROM (VALUES ('a', 0), ('b', 1)) AS sibling(n, ordinal);
INSERT INTO cubitus_cube (id, database_id, assl_id, name, dsv_id)
SELECT probe_id('cube-' || n), probe_id('db'), n, upper(n), probe_id('dsv') FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_measure_group (id, database_id, cube_id, assl_id, name, datasource_id, dsv_id, fact_relation_id, grain_column)
SELECT probe_id('group-' || n), probe_id('db'), probe_id('cube-a'), n, upper(n), probe_id('source'), probe_id('dsv'), probe_id('relation'), 'id'
FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_measure (id, database_id, measure_group_id, assl_id, name, dsv_id, relation_id, column_name, aggregator, data_type)
SELECT probe_id('measure-' || n), probe_id('db'), probe_id('group-a'), n, upper(n), probe_id('dsv'), probe_id('relation'), 'id', 'count', 'Integer'
FROM (VALUES ('a'), ('b')) AS sibling(n);
INSERT INTO cubitus_dimension_usage (id, database_id, measure_group_id, dimension_id, name, dsv_id, fact_relation_id, foreign_key)
SELECT probe_id('usage-' || n), probe_id('db'), probe_id('group-a'), probe_id('dimension-' || n), upper(n), probe_id('dsv'), probe_id('relation'), 'id'
FROM (VALUES ('a'), ('b')) AS sibling(n);
COMMIT;

-- Snapshot all original identities/parents/bindings independently of mutable names/ordinals/versions.
CREATE TEMP TABLE probe_objects (table_name text, id uuid, original jsonb);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['cubitus_cube', 'cubitus_dimension', 'cubitus_measure_group', 'cubitus_measure',
        'cubitus_dimension_attribute', 'cubitus_hierarchy', 'cubitus_level', 'cubitus_dimension_usage'] LOOP
        EXECUTE format('INSERT INTO probe_objects SELECT $1, id, to_jsonb(t) - ARRAY[''name'', ''ordinal'', ''definition_version''] FROM %I t', t) USING t;
    END LOOP;
END;
$$;

-- The repository visits the candidate's new ordinal order: B moves to 0 while A still owns 0.
BEGIN;
UPDATE cubitus_dimension SET definition_version = definition_version + 1 WHERE id = probe_id('dimension-a');
UPDATE cubitus_level SET ordinal = 0 WHERE id = probe_id('level-b');
UPDATE cubitus_level SET ordinal = 1 WHERE id = probe_id('level-a');
COMMIT;
DO $$ BEGIN
    IF (SELECT ordinal FROM cubitus_level WHERE id = probe_id('level-b')) <> 0
        OR (SELECT ordinal FROM cubitus_level WHERE id = probe_id('level-a')) <> 1 THEN
        RAISE EXCEPTION 'Retained stable-ID level reorder was not persisted';
    END IF;
END; $$;

-- Candidate's new leading level is inserted before either existing level shifts out of the way.
BEGIN;
UPDATE cubitus_dimension SET definition_version = definition_version + 1 WHERE id = probe_id('dimension-a');
INSERT INTO cubitus_level (id, database_id, dimension_id, hierarchy_id, assl_id, name, attribute_id, ordinal)
VALUES (probe_id('level-leading'), probe_id('db'), probe_id('dimension-a'), probe_id('hierarchy-a'), 'leading', 'Leading', probe_id('attribute-a'), 0);
UPDATE cubitus_level SET ordinal = 1 WHERE id = probe_id('level-b');
UPDATE cubitus_level SET ordinal = 2 WHERE id = probe_id('level-a');
COMMIT;
DO $$ BEGIN
    IF (SELECT count(*) FROM cubitus_level) <> 3
        OR (SELECT ordinal FROM cubitus_level WHERE id = probe_id('level-leading')) <> 0
        OR (SELECT ordinal FROM cubitus_level WHERE id = probe_id('level-b')) <> 1
        OR (SELECT ordinal FROM cubitus_level WHERE id = probe_id('level-a')) <> 2 THEN
        RAISE EXCEPTION 'Leading level insertion did not preserve all retained identities/positions';
    END IF;
END; $$;

-- Every Task 7 mutable sibling-name scope must permit an atomic two-retained-ID swap.
BEGIN;
DO $$
DECLARE t text; prefix text; version_update text;
BEGIN
    FOR t, prefix IN SELECT * FROM (VALUES ('cubitus_cube', 'cube'), ('cubitus_dimension', 'dimension'),
        ('cubitus_measure_group', 'group'), ('cubitus_measure', 'measure'), ('cubitus_dimension_attribute', 'attribute'),
        ('cubitus_hierarchy', 'hierarchy'), ('cubitus_level', 'level'), ('cubitus_dimension_usage', 'usage')) AS scope(t, prefix) LOOP
        version_update := CASE WHEN t IN ('cubitus_cube', 'cubitus_dimension', 'cubitus_measure_group')
            THEN ', definition_version = definition_version + 1' ELSE '' END;
        EXECUTE format('UPDATE %I SET name = $1%s WHERE id = $2', t, version_update) USING 'B', probe_id(prefix || '-a');
        EXECUTE format('UPDATE %I SET name = $1%s WHERE id = $2', t, version_update) USING 'A', probe_id(prefix || '-b');
    END LOOP;
END;
$$;
COMMIT;
DO $$
DECLARE t text; prefix text; actual text; retained record; snapshot jsonb;
BEGIN
    FOR t, prefix IN SELECT * FROM (VALUES ('cubitus_cube', 'cube'), ('cubitus_dimension', 'dimension'),
        ('cubitus_measure_group', 'group'), ('cubitus_measure', 'measure'), ('cubitus_dimension_attribute', 'attribute'),
        ('cubitus_hierarchy', 'hierarchy'), ('cubitus_level', 'level'), ('cubitus_dimension_usage', 'usage')) AS scope(t, prefix) LOOP
        EXECUTE format('SELECT name FROM %I WHERE id = $1', t) INTO actual USING probe_id(prefix || '-a');
        IF actual IS DISTINCT FROM 'B' THEN RAISE EXCEPTION 'Name swap failed for %', t; END IF;
        EXECUTE format('SELECT name FROM %I WHERE id = $1', t) INTO actual USING probe_id(prefix || '-b');
        IF actual IS DISTINCT FROM 'A' THEN RAISE EXCEPTION 'Name swap failed for %', t; END IF;
    END LOOP;
    FOR retained IN SELECT * FROM probe_objects LOOP
        EXECUTE format('SELECT to_jsonb(t) - ARRAY[''name'', ''ordinal'', ''definition_version''] FROM %I t WHERE id = $1', retained.table_name)
            INTO snapshot USING retained.id;
        IF snapshot IS DISTINCT FROM retained.original THEN RAISE EXCEPTION 'Retained identity/parent/binding changed: %', retained.table_name; END IF;
    END LOOP;
END;
$$;

-- Deferral must not weaken final uniqueness: force the same checks performed at commit.
BEGIN;
DO $$
DECLARE t text; prefix text; version_update text;
BEGIN
    FOR t, prefix IN SELECT * FROM (VALUES ('cubitus_cube', 'cube'), ('cubitus_dimension', 'dimension'),
        ('cubitus_measure_group', 'group'), ('cubitus_measure', 'measure'), ('cubitus_dimension_attribute', 'attribute'),
        ('cubitus_hierarchy', 'hierarchy'), ('cubitus_level', 'level'), ('cubitus_dimension_usage', 'usage')) AS scope(t, prefix) LOOP
        version_update := CASE WHEN t IN ('cubitus_cube', 'cubitus_dimension', 'cubitus_measure_group')
            THEN ', definition_version = definition_version + 1' ELSE '' END;
        BEGIN
            EXECUTE format('UPDATE %I SET name = $1%s WHERE id = $2', t, version_update) USING 'A', probe_id(prefix || '-a');
            SET CONSTRAINTS ALL IMMEDIATE;
            RAISE EXCEPTION 'Final duplicate name accepted: %', t;
        EXCEPTION WHEN unique_violation THEN NULL;
        END;
    END LOOP;
    BEGIN
        UPDATE cubitus_level SET ordinal = 0 WHERE id = probe_id('level-a');
        SET CONSTRAINTS ALL IMMEDIATE;
        RAISE EXCEPTION 'Final duplicate level ordinal accepted';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
END;
$$;
ROLLBACK;

-- Immutable IDs/ASSL IDs remain rejected immediately by the existing identity triggers.
DO $$
DECLARE t text; prefix text;
BEGIN
    FOR t, prefix IN SELECT * FROM (VALUES ('cubitus_cube', 'cube'), ('cubitus_dimension', 'dimension'),
        ('cubitus_measure_group', 'group'), ('cubitus_measure', 'measure'), ('cubitus_dimension_attribute', 'attribute'),
        ('cubitus_hierarchy', 'hierarchy'), ('cubitus_level', 'level'), ('cubitus_dimension_usage', 'usage')) AS scope(t, prefix) LOOP
        BEGIN
            EXECUTE format('UPDATE %I SET id = $1 WHERE id = $2', t) USING probe_id('replacement-id'), probe_id(prefix || '-a');
            RAISE EXCEPTION 'Stable ID mutation accepted: %', t;
        EXCEPTION WHEN check_violation THEN NULL;
        END;
        IF t <> 'cubitus_dimension_usage' THEN
            BEGIN
                EXECUTE format('UPDATE %I SET assl_id = $1 WHERE id = $2', t) USING 'replaced', probe_id(prefix || '-a');
                RAISE EXCEPTION 'ASSL ID mutation accepted: %', t;
            EXCEPTION WHEN check_violation THEN NULL;
            END;
        END IF;
    END LOOP;
END;
$$;
SELECT 'retained-level reorder, leading insertion, all sibling-name swaps, final uniqueness, and immutable identities passed' AS result;
