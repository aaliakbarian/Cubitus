CREATE TABLE cubitus_role (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL REFERENCES cubitus_database(id) ON DELETE CASCADE,
    assl_id text COLLATE "C" NOT NULL CHECK (length(btrim(assl_id)) > 0),
    name text NOT NULL CHECK (length(btrim(name)) > 0),
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    UNIQUE (database_id, id),
    UNIQUE (database_id, assl_id),
    UNIQUE (database_id, name)
);

CREATE FUNCTION cubitus_guard_role_identity_versions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id OR NEW.database_id <> OLD.database_id OR NEW.assl_id <> OLD.assl_id THEN
        RAISE EXCEPTION 'Managed Role identity is immutable' USING ERRCODE = '23514';
    END IF;
    IF NEW.definition_version < OLD.definition_version THEN
        RAISE EXCEPTION 'Managed Role version cannot decrease' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_role_identity_versions BEFORE UPDATE ON cubitus_role
    FOR EACH ROW EXECUTE FUNCTION cubitus_guard_role_identity_versions();

CREATE TABLE cubitus_role_member (
    database_id uuid NOT NULL,
    role_id uuid NOT NULL,
    issuer text COLLATE "C" NOT NULL CHECK (length(btrim(issuer)) > 0),
    subject text COLLATE "C" NOT NULL CHECK (length(btrim(subject)) > 0),
    PRIMARY KEY (database_id, role_id, issuer, subject),
    FOREIGN KEY (database_id, role_id) REFERENCES cubitus_role(database_id, id) ON DELETE CASCADE
);
CREATE INDEX cubitus_role_member_identity ON cubitus_role_member (issuer, subject, database_id);

CREATE TABLE cubitus_database_permission (
    database_id uuid NOT NULL,
    role_id uuid NOT NULL,
    permission text COLLATE "C" NOT NULL CHECK (permission IN ('ADMINISTER', 'READ_DEFINITION', 'PROCESS')),
    PRIMARY KEY (database_id, role_id, permission),
    FOREIGN KEY (database_id, role_id) REFERENCES cubitus_role(database_id, id) ON DELETE CASCADE
);

CREATE FUNCTION cubitus_guard_bootstrap_administrator() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.bootstrap THEN
        IF TG_OP = 'DELETE' THEN
            RAISE EXCEPTION 'Bootstrap administrator cannot be removed' USING ERRCODE = '23514';
        END IF;
        IF NEW.bootstrap IS DISTINCT FROM true OR NEW.issuer IS DISTINCT FROM OLD.issuer
            OR NEW.subject IS DISTINCT FROM OLD.subject THEN
            RAISE EXCEPTION 'Bootstrap administrator cannot be changed' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cubitus_bootstrap_administrator_immutable BEFORE UPDATE OR DELETE ON cubitus_server_administrator
    FOR EACH ROW EXECUTE FUNCTION cubitus_guard_bootstrap_administrator();
