-- Previously unrecorded values cannot be recovered. Backfill the former discovery
-- canonicalization for existing metadata; new writes preserve the authored values.
ALTER TABLE cubitus_dsv_column ADD COLUMN xsd_type text NOT NULL DEFAULT 'string'
    CHECK (xsd_type IN ('string', 'boolean', 'byte', 'short', 'int', 'integer', 'long',
        'unsignedByte', 'unsignedShort', 'unsignedInt', 'unsignedLong', 'decimal', 'float',
        'double', 'date', 'dateTime', 'time', 'duration', 'base64Binary', 'hexBinary'));
ALTER TABLE cubitus_hierarchy ADD COLUMN all_member_name text;
UPDATE cubitus_hierarchy SET all_member_name = 'All' WHERE has_all;
ALTER TABLE cubitus_hierarchy ADD CONSTRAINT cubitus_hierarchy_all_member_consistent
    CHECK (has_all = (all_member_name IS NOT NULL) AND (all_member_name IS NULL OR btrim(all_member_name) <> ''));
ALTER TABLE cubitus_dimension_usage ADD COLUMN attribute_id uuid;
UPDATE cubitus_dimension_usage u SET attribute_id = (
    SELECT a.id FROM cubitus_dimension_attribute a
    JOIN cubitus_dimension d ON d.database_id = a.database_id AND d.id = a.dimension_id
    WHERE d.database_id = u.database_id AND d.id = u.dimension_id
    -- Prefer the former serializer's inferred key attribute. A valid legacy
    -- dimension can have no matching attribute; its authored selection was not
    -- persisted, so use the first stable ASSL ID rather than rejecting the
    -- otherwise valid V008 model during upgrade.
    ORDER BY CASE WHEN a.relation_id = d.relation_id AND a.key_column = d.key_column THEN 0 ELSE 1 END,
        a.assl_id LIMIT 1
);
ALTER TABLE cubitus_dimension_usage ALTER COLUMN attribute_id SET NOT NULL;
ALTER TABLE cubitus_dimension_usage ADD CONSTRAINT cubitus_usage_attribute_fk
    FOREIGN KEY (database_id, dimension_id, attribute_id)
    REFERENCES cubitus_dimension_attribute(database_id, dimension_id, id)
    DEFERRABLE INITIALLY DEFERRED;
