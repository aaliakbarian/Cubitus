CREATE TABLE cubitus_datasource (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    assl_id text NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    jdbc_url text NOT NULL CHECK (jdbc_url ~ '^jdbc:[a-z][a-z0-9]*://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[A-Za-z0-9_-]+$'),
    driver_class text NOT NULL CHECK (driver_class ~ '^[A-Za-z_$][A-Za-z0-9_$]*([.][A-Za-z_$][A-Za-z0-9_$]*)+$'),
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    executable boolean NOT NULL DEFAULT false,
    UNIQUE (database_id, id),
    UNIQUE (database_id, assl_id),
    UNIQUE (database_id, name)
);
CREATE UNIQUE INDEX cubitus_one_executable_datasource ON cubitus_datasource(database_id) WHERE executable;

CREATE TABLE cubitus_datasource_property (
    database_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    property_name text NOT NULL CHECK (property_name IN ('user', 'ApplicationName', 'connectTimeout', 'socketTimeout', 'ssl', 'sslmode', 'currentSchema')),
    property_value text NOT NULL CHECK (length(property_value) <= 1024),
    PRIMARY KEY (database_id, datasource_id, property_name),
    FOREIGN KEY (database_id, datasource_id) REFERENCES cubitus_datasource(database_id, id) ON DELETE CASCADE
);

CREATE TABLE cubitus_datasource_credential (
    database_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    credential_type text NOT NULL CHECK (credential_type = 'PASSWORD'),
    algorithm text NOT NULL CHECK (algorithm = 'AES/GCM/NoPadding'),
    format_version integer NOT NULL CHECK (format_version = 1),
    key_version integer NOT NULL CHECK (key_version > 0),
    ciphertext bytea NOT NULL CHECK (octet_length(ciphertext) <= 65536),
    nonce bytea NOT NULL CHECK (octet_length(nonce) = 12),
    tag bytea NOT NULL CHECK (octet_length(tag) = 16),
    PRIMARY KEY (database_id, datasource_id, credential_type),
    UNIQUE (database_id, datasource_id),
    UNIQUE (key_version, nonce),
    FOREIGN KEY (database_id, datasource_id) REFERENCES cubitus_datasource(database_id, id) ON DELETE CASCADE
);
ALTER TABLE cubitus_datasource ADD CONSTRAINT cubitus_datasource_password_fk
    FOREIGN KEY (database_id, id) REFERENCES cubitus_datasource_credential(database_id, datasource_id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE FUNCTION cubitus_guard_datasource_identity_versions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.database_id <> OLD.database_id OR NEW.assl_id <> OLD.assl_id
        OR NEW.definition_version <= OLD.definition_version THEN
        RAISE EXCEPTION 'DataSource identity is immutable and version must advance' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_datasource_identity_versions BEFORE UPDATE ON cubitus_datasource
    FOR EACH ROW EXECUTE FUNCTION cubitus_guard_datasource_identity_versions();

CREATE FUNCTION cubitus_require_executable_datasource() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE parent uuid;
BEGIN
    IF TG_TABLE_NAME = 'cubitus_database' THEN
        parent := NEW.id;
    ELSIF TG_OP = 'DELETE' THEN
        parent := OLD.database_id;
    ELSE
        parent := NEW.database_id;
    END IF;
    IF EXISTS (SELECT 1 FROM cubitus_database WHERE id = parent AND queryable)
        AND (SELECT count(*) FROM cubitus_datasource WHERE database_id = parent AND executable) <> 1 THEN
        RAISE EXCEPTION 'Queryable Database requires exactly one executable DataSource' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER cubitus_database_requires_source AFTER INSERT OR UPDATE ON cubitus_database
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION cubitus_require_executable_datasource();
CREATE CONSTRAINT TRIGGER cubitus_datasource_requires_executable AFTER INSERT OR UPDATE OR DELETE ON cubitus_datasource
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION cubitus_require_executable_datasource();
