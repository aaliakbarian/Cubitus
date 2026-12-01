CREATE TABLE cubitus_dsv (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    datasource_id uuid NOT NULL,
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    UNIQUE (database_id, id),
    UNIQUE (database_id, id, datasource_id),
    UNIQUE (database_id, assl_id),
    UNIQUE (database_id, name),
    FOREIGN KEY (database_id, datasource_id) REFERENCES cubitus_datasource(database_id, id)
);

CREATE TABLE cubitus_dsv_relation (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    relation_type text NOT NULL CHECK (relation_type IN ('TABLE', 'VIEW')),
    schema_name text CHECK (schema_name IS NULL OR btrim(schema_name) <> ''),
    relation_name text NOT NULL CHECK (btrim(relation_name) <> ''),
    alias text NOT NULL CHECK (btrim(alias) <> ''),
    UNIQUE (database_id, dsv_id, id),
    UNIQUE (database_id, dsv_id, assl_id),
    UNIQUE (database_id, dsv_id, alias),
    FOREIGN KEY (database_id, dsv_id, datasource_id) REFERENCES cubitus_dsv(database_id, id, datasource_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dsv_column (
    database_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    relation_id uuid NOT NULL,
    column_name text NOT NULL CHECK (btrim(column_name) <> ''),
    PRIMARY KEY (database_id, dsv_id, relation_id, column_name),
    FOREIGN KEY (database_id, dsv_id, relation_id) REFERENCES cubitus_dsv_relation(database_id, dsv_id, id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dsv_primary_key (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    relation_id uuid NOT NULL,
    column_name text NOT NULL,
    UNIQUE (database_id, dsv_id, id),
    UNIQUE (database_id, dsv_id, assl_id),
    UNIQUE (database_id, dsv_id, relation_id),
    FOREIGN KEY (database_id, dsv_id, relation_id, column_name)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dsv_relationship (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    join_type text NOT NULL CHECK (join_type = 'INNER'),
    left_relation_id uuid NOT NULL,
    left_column text NOT NULL,
    right_relation_id uuid NOT NULL,
    right_column text NOT NULL,
    CHECK (left_relation_id <> right_relation_id),
    UNIQUE (database_id, dsv_id, id),
    UNIQUE (database_id, dsv_id, assl_id),
    FOREIGN KEY (database_id, dsv_id, left_relation_id, left_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, right_relation_id, right_column)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE cubitus_dsv_binding (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    dsv_id uuid NOT NULL,
    object_id text NOT NULL CHECK (btrim(object_id) <> ''),
    usage text NOT NULL CHECK (usage IN ('FACT', 'LEVEL', 'MEASURE', 'KEY')),
    relation_id uuid NOT NULL,
    column_name text,
    CHECK ((usage = 'FACT' AND column_name IS NULL) OR (usage <> 'FACT' AND column_name IS NOT NULL)),
    UNIQUE (database_id, dsv_id, id),
    UNIQUE (database_id, dsv_id, object_id, usage),
    FOREIGN KEY (database_id, dsv_id, relation_id) REFERENCES cubitus_dsv_relation(database_id, dsv_id, id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dsv_id, relation_id, column_name)
        REFERENCES cubitus_dsv_column(database_id, dsv_id, relation_id, column_name)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);

CREATE FUNCTION cubitus_guard_dsv_identity_versions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.database_id <> OLD.database_id OR NEW.assl_id <> OLD.assl_id
        OR NEW.definition_version <= OLD.definition_version THEN
        RAISE EXCEPTION 'DataSourceView identity is immutable and version must advance' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_dsv_identity_versions BEFORE UPDATE ON cubitus_dsv
    FOR EACH ROW EXECUTE FUNCTION cubitus_guard_dsv_identity_versions();
