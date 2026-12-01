CREATE TABLE cubitus_cube (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> '' AND left(lower(name), 13) <> '__cubitus_mg_'),
    dsv_id uuid NOT NULL,
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    UNIQUE (database_id, id), UNIQUE (database_id, id, dsv_id),
    UNIQUE (database_id, assl_id), UNIQUE (database_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id) REFERENCES cubitus_dsv(database_id, id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dimension (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    dsv_id uuid NOT NULL,
    relation_id uuid NOT NULL,
    key_column text NOT NULL,
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    UNIQUE (database_id, id), UNIQUE (database_id, id, dsv_id),
    UNIQUE (database_id, assl_id), UNIQUE (database_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, relation_id, key_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_measure_group (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    cube_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    datasource_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    fact_relation_id uuid NOT NULL,
    grain_column text NOT NULL,
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    UNIQUE (database_id, id), UNIQUE (database_id, id, dsv_id),
    UNIQUE (database_id, id, dsv_id, fact_relation_id),
    UNIQUE (database_id, cube_id, assl_id), UNIQUE (database_id, cube_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, cube_id, dsv_id) REFERENCES cubitus_cube(database_id, id, dsv_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, datasource_id) REFERENCES cubitus_dsv(database_id, id, datasource_id)
        DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, fact_relation_id, grain_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_measure (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    measure_group_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    dsv_id uuid NOT NULL,
    relation_id uuid NOT NULL,
    column_name text NOT NULL,
    aggregator text NOT NULL CHECK (aggregator IN ('sum', 'count', 'min', 'max', 'avg', 'distinct-count')),
    data_type text NOT NULL CHECK (data_type IN ('String', 'Numeric', 'Integer')),
    format_string text,
    UNIQUE (database_id, id), UNIQUE (database_id, measure_group_id, assl_id),
    UNIQUE (database_id, measure_group_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, measure_group_id, dsv_id, relation_id)
        REFERENCES cubitus_measure_group(database_id, id, dsv_id, fact_relation_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, relation_id, column_name)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dimension_attribute (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dimension_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    dsv_id uuid NOT NULL,
    relation_id uuid NOT NULL,
    key_column text NOT NULL,
    name_column text,
    data_type text NOT NULL CHECK (data_type IN ('String', 'Numeric', 'Integer', 'Boolean', 'Date', 'Time', 'Timestamp')),
    UNIQUE (database_id, id), UNIQUE (database_id, dimension_id, id),
    UNIQUE (database_id, dimension_id, assl_id), UNIQUE (database_id, dimension_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id, dsv_id) REFERENCES cubitus_dimension(database_id, id, dsv_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, relation_id, key_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, relation_id, name_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_hierarchy (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dimension_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    has_all boolean NOT NULL,
    UNIQUE (database_id, id), UNIQUE (database_id, dimension_id, id),
    UNIQUE (database_id, dimension_id, assl_id), UNIQUE (database_id, dimension_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id) REFERENCES cubitus_dimension(database_id, id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_level (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dimension_id uuid NOT NULL,
    hierarchy_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    attribute_id uuid NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    UNIQUE (database_id, id), UNIQUE (database_id, hierarchy_id, assl_id),
    UNIQUE (database_id, hierarchy_id, name) DEFERRABLE INITIALLY DEFERRED,
    UNIQUE (database_id, hierarchy_id, ordinal) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id, hierarchy_id) REFERENCES cubitus_hierarchy(database_id, dimension_id, id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id, attribute_id) REFERENCES cubitus_dimension_attribute(database_id, dimension_id, id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dimension_usage (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    measure_group_id uuid NOT NULL,
    dimension_id uuid NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    dsv_id uuid NOT NULL,
    fact_relation_id uuid NOT NULL,
    foreign_key text NOT NULL,
    UNIQUE (database_id, id), UNIQUE (database_id, measure_group_id, name) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, measure_group_id, dsv_id, fact_relation_id)
        REFERENCES cubitus_measure_group(database_id, id, dsv_id, fact_relation_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id, dsv_id) REFERENCES cubitus_dimension(database_id, id, dsv_id)
        DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, fact_relation_id, foreign_key)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE FUNCTION cubitus_guard_multidimensional_identity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE field text;
BEGIN
    FOREACH field IN ARRAY TG_ARGV LOOP
        IF to_jsonb(NEW) -> field IS DISTINCT FROM to_jsonb(OLD) -> field THEN
            RAISE EXCEPTION 'Managed object identity is immutable' USING ERRCODE = '23514';
        END IF;
    END LOOP;
    IF to_jsonb(NEW) ? 'definition_version' AND
        (to_jsonb(NEW) ->> 'definition_version')::bigint <= (to_jsonb(OLD) ->> 'definition_version')::bigint THEN
        RAISE EXCEPTION 'Managed object definition version must advance' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_cube_identity BEFORE UPDATE ON cubitus_cube FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'assl_id');
CREATE TRIGGER cubitus_dimension_identity BEFORE UPDATE ON cubitus_dimension FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'assl_id');
CREATE TRIGGER cubitus_measure_group_identity BEFORE UPDATE ON cubitus_measure_group FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'cube_id', 'assl_id');
CREATE TRIGGER cubitus_measure_identity BEFORE UPDATE ON cubitus_measure FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'measure_group_id', 'assl_id');
CREATE TRIGGER cubitus_dimension_attribute_identity BEFORE UPDATE ON cubitus_dimension_attribute FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'dimension_id', 'assl_id');
CREATE TRIGGER cubitus_hierarchy_identity BEFORE UPDATE ON cubitus_hierarchy FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'dimension_id', 'assl_id');
CREATE TRIGGER cubitus_level_identity BEFORE UPDATE ON cubitus_level FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'dimension_id', 'hierarchy_id', 'assl_id');
CREATE TRIGGER cubitus_dimension_usage_identity BEFORE UPDATE ON cubitus_dimension_usage FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'measure_group_id');
