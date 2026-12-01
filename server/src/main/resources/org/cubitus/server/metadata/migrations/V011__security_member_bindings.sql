-- Legacy literals have no trusted author-time path. Bind only when every literal
-- proves the current target unambiguously; otherwise abort the entire upgrade.
ALTER TABLE cubitus_security_permission ADD COLUMN source_dimension_name text;
ALTER TABLE cubitus_security_permission ADD COLUMN source_attribute_name text;

CREATE FUNCTION pg_temp.cubitus_valid_static_binding(input text, dim text, attr text)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE
    pos integer := 1; n integer := char_length(input); ch text; part text;
    parts text[] := ARRAY[]::text[]; keys boolean[] := ARRAY[]::boolean[]; is_key boolean;
    prefix_len integer;
BEGIN
    IF input IS NULL OR char_length(input) > 65534 THEN RETURN false; END IF;
    LOOP
        is_key := false;
        IF substr(input, pos, 1) = '&' THEN is_key := true; pos := pos + 1; END IF;
        IF substr(input, pos, 1) <> '[' THEN RETURN false; END IF;
        pos := pos + 1; part := '';
        LOOP
            IF pos > n THEN RETURN false; END IF;
            ch := substr(input, pos, 1); pos := pos + 1;
            IF ascii(ch) < 32 OR ascii(ch) BETWEEN 127 AND 159 THEN RETURN false; END IF;
            IF ch = ']' THEN
                IF substr(input, pos, 1) = ']' THEN part := part || ']'; pos := pos + 1;
                ELSE EXIT; END IF;
            ELSE part := part || ch; END IF;
        END LOOP;
        IF part = '' THEN RETURN false; END IF;
        parts := array_append(parts, part); keys := array_append(keys, is_key);
        IF pos > n THEN EXIT; END IF;
        IF substr(input, pos, 1) <> '.' THEN RETURN false; END IF;
        pos := pos + 1;
    END LOOP;
    -- The standard public form is [dimension].[attribute]. Native legacy
    -- forms may use [dimension.attribute] or the same-named [dimension].
    IF array_length(parts, 1) >= 3 AND NOT keys[1] AND NOT keys[2]
       AND parts[1] COLLATE "C" = dim COLLATE "C" AND parts[2] COLLATE "C" = attr COLLATE "C" THEN prefix_len := 2;
    ELSIF array_length(parts, 1) >= 2 AND NOT keys[1]
       AND ((parts[1] COLLATE "C" = (dim || '.' || attr) COLLATE "C" AND position('.' IN dim) = 0 AND position('.' IN attr) = 0)
            OR (dim COLLATE "C" = attr COLLATE "C" AND parts[1] COLLATE "C" = dim COLLATE "C")) THEN prefix_len := 1;
    ELSE RETURN false; END IF;
    IF array_length(parts, 1) = prefix_len + 1 THEN RETURN true; END IF;
    RETURN array_length(parts, 1) = prefix_len + 2 AND NOT keys[prefix_len + 1]
        AND parts[prefix_len + 1] COLLATE "C" = attr COLLATE "C";
END;
$$;

-- Backfill is not an authoring change and must not advance definition versions.
-- The migration transaction restores this trigger automatically on failure.
ALTER TABLE cubitus_security_permission DISABLE TRIGGER cubitus_security_permission_identity;
UPDATE cubitus_security_permission a
SET source_dimension_name = CASE WHEN p.usage_id IS NULL THEN d.name ELSE u.name END,
    source_attribute_name = da.name
FROM cubitus_security_permission p
JOIN cubitus_dimension d ON d.database_id = p.database_id AND d.id = p.dimension_id
LEFT JOIN cubitus_dimension_usage u ON u.database_id = p.database_id AND u.id = p.usage_id
JOIN cubitus_dimension_attribute da ON da.database_id = p.database_id AND da.dimension_id = p.dimension_id
WHERE a.kind = 'ATTRIBUTE' AND (a.allowed_present OR a.denied_present)
  AND a.database_id = p.database_id AND a.parent_id = p.id
  AND da.id = a.attribute_id AND (p.usage_id IS NULL OR u.id IS NOT NULL);
-- Flush and validate deferred constraint triggers before ALTER TABLE; a populated
-- backfill queues events even though the protected target identities do not change.
SET CONSTRAINTS ALL IMMEDIATE;
ALTER TABLE cubitus_security_permission ENABLE TRIGGER cubitus_security_permission_identity;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM cubitus_security_permission a WHERE a.kind = 'ATTRIBUTE'
        AND (a.allowed_present OR a.denied_present)
        AND (a.source_dimension_name IS NULL OR a.source_attribute_name IS NULL
          OR EXISTS (SELECT 1 FROM cubitus_security_member m
              WHERE m.database_id = a.database_id AND m.permission_id = a.id
                AND NOT pg_temp.cubitus_valid_static_binding(m.unique_name, a.source_dimension_name, a.source_attribute_name))
          OR (SELECT count(*) FROM cubitus_security_member m
              WHERE m.database_id = a.database_id AND m.permission_id = a.id) > 10000)) THEN
        RAISE EXCEPTION 'Cannot safely bind legacy static security members; repair the affected definition before upgrade' USING ERRCODE = '23514';
    END IF;
END;
$$;

ALTER TABLE cubitus_security_permission ADD CONSTRAINT cubitus_security_member_binding_valid CHECK (
    (source_dimension_name IS NULL AND source_attribute_name IS NULL AND NOT (allowed_present OR denied_present)) OR
    (kind = 'ATTRIBUTE' AND source_dimension_name IS NOT NULL AND btrim(source_dimension_name) <> ''
        AND source_attribute_name IS NOT NULL AND btrim(source_attribute_name) <> '')
);
