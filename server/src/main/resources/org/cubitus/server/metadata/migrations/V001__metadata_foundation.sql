CREATE TABLE IF NOT EXISTS cubitus_schema_history (
    version integer PRIMARY KEY CHECK (version > 0),
    description text NOT NULL,
    checksum varchar(64) NOT NULL CHECK (checksum ~ '^[a-f0-9]{64}$'),
    installed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE cubitus_database (
    id uuid PRIMARY KEY,
    assl_id text NOT NULL UNIQUE CHECK (btrim(assl_id) <> ''),
    name text NOT NULL UNIQUE CHECK (btrim(name) <> ''),
    model_version bigint NOT NULL DEFAULT 0 CHECK (model_version >= 0),
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    security_version bigint NOT NULL DEFAULT 0 CHECK (security_version >= 0),
    queryable boolean NOT NULL DEFAULT false,
    current_generation_id uuid,
    CHECK (queryable = (current_generation_id IS NOT NULL))
);

CREATE TABLE cubitus_published_generation (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    model_version bigint NOT NULL CHECK (model_version >= 0),
    security_version bigint NOT NULL CHECK (security_version >= 0),
    published_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (database_id, model_version),
    UNIQUE (database_id, id)
);

ALTER TABLE cubitus_database ADD CONSTRAINT cubitus_database_current_generation_fk
    FOREIGN KEY (id, current_generation_id) REFERENCES cubitus_published_generation(database_id, id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE FUNCTION cubitus_guard_database_identity_versions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.assl_id <> OLD.assl_id THEN
        RAISE EXCEPTION 'Managed Database identity is immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.model_version < OLD.model_version OR NEW.definition_version < OLD.definition_version
        OR NEW.security_version < OLD.security_version THEN
        RAISE EXCEPTION 'Managed Database versions cannot decrease' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_database_identity_versions BEFORE UPDATE ON cubitus_database
    FOR EACH ROW EXECUTE FUNCTION cubitus_guard_database_identity_versions();

CREATE TABLE cubitus_metadata_change (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    old_model_version bigint NOT NULL CHECK (old_model_version >= 0),
    new_model_version bigint NOT NULL CHECK (new_model_version >= old_model_version),
    old_security_version bigint NOT NULL CHECK (old_security_version >= 0),
    new_security_version bigint NOT NULL CHECK (new_security_version >= old_security_version),
    object_id uuid NOT NULL,
    object_type text NOT NULL CHECK (btrim(object_type) <> ''),
    old_definition_version bigint NOT NULL CHECK (old_definition_version >= 0),
    new_definition_version bigint NOT NULL CHECK (new_definition_version >= old_definition_version),
    change_kinds text[] NOT NULL CHECK (cardinality(change_kinds) > 0
        AND array_position(change_kinds, NULL) IS NULL
        AND change_kinds <@ ARRAY['PRESENTATION', 'SEMANTIC', 'BINDING', 'SECURITY', 'SOURCE', 'PHYSICAL', 'STRUCTURAL']::text[]),
    actor_issuer text NOT NULL CHECK (btrim(actor_issuer) <> ''),
    actor_subject text NOT NULL CHECK (btrim(actor_subject) <> ''),
    correlation_id uuid NOT NULL,
    committed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE cubitus_metadata_change_reference (
    id uuid PRIMARY KEY,
    change_id uuid NOT NULL REFERENCES cubitus_metadata_change(id) ON DELETE CASCADE,
    source_id uuid NOT NULL,
    source_type text NOT NULL CHECK (btrim(source_type) <> ''),
    target_id uuid NOT NULL,
    target_type text NOT NULL CHECK (btrim(target_type) <> ''),
    UNIQUE (change_id, source_id, source_type, target_id, target_type)
);
