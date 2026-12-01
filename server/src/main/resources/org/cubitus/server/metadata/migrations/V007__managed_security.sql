-- Extend the Task 3 security model. Operational flags remain in cubitus_database_permission.
ALTER TABLE cubitus_role DROP CONSTRAINT cubitus_role_database_id_name_key;
ALTER TABLE cubitus_role ADD CONSTRAINT cubitus_role_database_id_name_key
    UNIQUE (database_id, name) DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE cubitus_dimension_usage ADD CONSTRAINT cubitus_dimension_usage_security_target
    UNIQUE (database_id, id, dimension_id);

CREATE TABLE cubitus_security_permission (
    id uuid PRIMARY KEY,
    database_id uuid NOT NULL,
    role_id uuid NOT NULL,
    parent_id uuid,
    kind text COLLATE "C" NOT NULL CHECK (kind IN ('DATABASE', 'CUBE', 'DIMENSION', 'ATTRIBUTE')),
    assl_id text COLLATE "C" NOT NULL CHECK (btrim(assl_id) <> ''),
    name text NOT NULL CHECK (btrim(name) <> ''),
    definition_version bigint NOT NULL DEFAULT 0 CHECK (definition_version >= 0),
    cube_id uuid,
    dimension_id uuid,
    usage_id uuid,
    attribute_id uuid,
    read_access text COLLATE "C" NOT NULL CHECK (read_access IN ('NONE', 'ALLOWED')),
    visual_totals boolean NOT NULL DEFAULT false,
    allowed_present boolean NOT NULL DEFAULT false,
    denied_present boolean NOT NULL DEFAULT false,
    UNIQUE (database_id, id), UNIQUE (database_id, role_id, id),
    UNIQUE NULLS NOT DISTINCT (database_id, role_id, kind, parent_id, cube_id, dimension_id, usage_id, attribute_id)
        DEFERRABLE INITIALLY DEFERRED,
    UNIQUE NULLS NOT DISTINCT (database_id, kind, parent_id, cube_id, dimension_id, usage_id, assl_id)
        DEFERRABLE INITIALLY DEFERRED,
    CHECK (NOT (allowed_present AND denied_present)),
    CHECK (kind = 'ATTRIBUTE' OR NOT (visual_totals OR allowed_present OR denied_present)),
    CHECK (read_access = 'ALLOWED' OR NOT (visual_totals OR allowed_present OR denied_present)),
    CHECK (
        kind = 'DATABASE' AND parent_id IS NULL AND cube_id IS NULL AND dimension_id IS NULL AND usage_id IS NULL AND attribute_id IS NULL AND read_access = 'NONE'
        OR kind = 'CUBE' AND parent_id IS NULL AND cube_id IS NOT NULL AND dimension_id IS NULL AND usage_id IS NULL AND attribute_id IS NULL
        OR kind = 'DIMENSION' AND dimension_id IS NOT NULL AND attribute_id IS NULL
            AND ((parent_id IS NULL AND cube_id IS NULL AND usage_id IS NULL) OR (parent_id IS NOT NULL AND cube_id IS NOT NULL AND usage_id IS NOT NULL))
        OR kind = 'ATTRIBUTE' AND parent_id IS NOT NULL AND dimension_id IS NOT NULL AND usage_id IS NULL AND attribute_id IS NOT NULL
    ),
    FOREIGN KEY (database_id, role_id) REFERENCES cubitus_role(database_id, id) ON DELETE CASCADE,
    FOREIGN KEY (database_id, role_id, parent_id) REFERENCES cubitus_security_permission(database_id, role_id, id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, cube_id) REFERENCES cubitus_cube(database_id, id) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id) REFERENCES cubitus_dimension(database_id, id) DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, usage_id, dimension_id) REFERENCES cubitus_dimension_usage(database_id, id, dimension_id)
        DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (database_id, dimension_id, attribute_id) REFERENCES cubitus_dimension_attribute(database_id, dimension_id, id)
        DEFERRABLE INITIALLY DEFERRED
);
CREATE TRIGGER cubitus_security_permission_identity BEFORE UPDATE ON cubitus_security_permission FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'role_id', 'parent_id', 'kind', 'assl_id', 'cube_id', 'dimension_id', 'usage_id', 'attribute_id');

CREATE TABLE cubitus_security_member (
    database_id uuid NOT NULL,
    permission_id uuid NOT NULL,
    set_kind text COLLATE "C" NOT NULL CHECK (set_kind IN ('ALLOWED', 'DENIED')),
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    unique_name text COLLATE "C" NOT NULL CHECK (btrim(unique_name) <> ''),
    PRIMARY KEY (database_id, permission_id, set_kind, ordinal),
    UNIQUE (database_id, permission_id, set_kind, unique_name),
    FOREIGN KEY (database_id, permission_id) REFERENCES cubitus_security_permission(database_id, id) ON DELETE CASCADE
);

-- Deferred ownership checks validate final replacements, including retained public target identities.
CREATE FUNCTION cubitus_check_security_parent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE current_row cubitus_security_permission; parent_row cubitus_security_permission; actual_cube uuid;
BEGIN
    SELECT * INTO current_row FROM cubitus_security_permission WHERE id = NEW.id;
    IF NOT FOUND THEN RETURN NULL; END IF;
    IF current_row.kind = 'DIMENSION' AND current_row.read_access = 'NONE'
        AND EXISTS (SELECT 1 FROM cubitus_security_permission WHERE parent_id = current_row.id) THEN
        RAISE EXCEPTION 'Unsupported denied dimension children' USING ERRCODE = '23514';
    END IF;
    IF current_row.kind = 'ATTRIBUTE' AND EXISTS (SELECT 1 FROM cubitus_security_member m
        WHERE m.database_id = current_row.database_id AND m.permission_id = current_row.id
            AND (m.set_kind = 'ALLOWED' AND NOT current_row.allowed_present OR m.set_kind = 'DENIED' AND NOT current_row.denied_present)) THEN
        RAISE EXCEPTION 'Unsupported static security member target' USING ERRCODE = '23514';
    END IF;
    IF current_row.parent_id IS NOT NULL THEN
        SELECT * INTO parent_row FROM cubitus_security_permission WHERE id = current_row.parent_id;
        IF current_row.kind = 'DIMENSION' THEN
            SELECT g.cube_id INTO actual_cube FROM cubitus_dimension_usage u JOIN cubitus_measure_group g
                ON g.database_id = u.database_id AND g.id = u.measure_group_id
                WHERE u.database_id = current_row.database_id AND u.id = current_row.usage_id;
            IF parent_row.kind IS DISTINCT FROM 'CUBE' OR actual_cube IS DISTINCT FROM current_row.cube_id
                OR parent_row.cube_id IS DISTINCT FROM current_row.cube_id THEN
                RAISE EXCEPTION 'Unsupported security target ownership' USING ERRCODE = '23514';
            END IF;
        ELSIF current_row.kind = 'ATTRIBUTE' THEN
            IF parent_row.kind IS DISTINCT FROM 'DIMENSION' OR parent_row.dimension_id IS DISTINCT FROM current_row.dimension_id
                OR parent_row.cube_id IS DISTINCT FROM current_row.cube_id OR parent_row.read_access <> 'ALLOWED' THEN
                RAISE EXCEPTION 'Unsupported security target ownership' USING ERRCODE = '23514';
            END IF;
        END IF;
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER cubitus_security_permission_parent AFTER INSERT OR UPDATE ON cubitus_security_permission
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION cubitus_check_security_parent();

CREATE FUNCTION cubitus_check_security_member() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE permission_row cubitus_security_permission;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM cubitus_security_member WHERE database_id = NEW.database_id
        AND permission_id = NEW.permission_id AND set_kind = NEW.set_kind AND ordinal = NEW.ordinal) THEN RETURN NULL; END IF;
    SELECT * INTO permission_row FROM cubitus_security_permission WHERE database_id = NEW.database_id AND id = NEW.permission_id;
    IF permission_row.kind IS DISTINCT FROM 'ATTRIBUTE'
        OR NEW.set_kind = 'ALLOWED' AND NOT permission_row.allowed_present
        OR NEW.set_kind = 'DENIED' AND NOT permission_row.denied_present THEN
        RAISE EXCEPTION 'Unsupported static security member target' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER cubitus_security_member_target AFTER INSERT OR UPDATE ON cubitus_security_member
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION cubitus_check_security_member();

-- Upgrade already-authored Task 3 permissions without changing their authority or semantic versions.
INSERT INTO cubitus_security_permission (id, database_id, role_id, kind, assl_id, name, read_access)
    SELECT md5('cubitus-database-permission:' || role_id::text)::uuid, database_id, role_id, 'DATABASE',
        'DatabasePermission_' || role_id::text, 'Database permission', 'NONE'
    FROM cubitus_database_permission GROUP BY database_id, role_id;
