-- Existing usage names were also their ASSL IDs. Keep that identity while allowing Name changes.
ALTER TABLE cubitus_dimension_usage ADD COLUMN assl_id text;
UPDATE cubitus_dimension_usage SET assl_id = name;
ALTER TABLE cubitus_dimension_usage ALTER COLUMN assl_id SET NOT NULL;
ALTER TABLE cubitus_dimension_usage ADD CONSTRAINT cubitus_dimension_usage_assl_id_nonempty CHECK (btrim(assl_id) <> '');
ALTER TABLE cubitus_dimension_usage ADD CONSTRAINT cubitus_dimension_usage_assl_id_unique UNIQUE (database_id, measure_group_id, assl_id);
DROP TRIGGER cubitus_dimension_usage_identity ON cubitus_dimension_usage;
CREATE TRIGGER cubitus_dimension_usage_identity BEFORE UPDATE ON cubitus_dimension_usage FOR EACH ROW
    EXECUTE FUNCTION cubitus_guard_multidimensional_identity('id', 'database_id', 'measure_group_id', 'dimension_id', 'assl_id');
