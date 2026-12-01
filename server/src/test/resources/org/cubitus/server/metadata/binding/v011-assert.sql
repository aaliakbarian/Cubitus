-- Run after the V009 fixture and actual V010–V012, in the same disposable database.
\set ON_ERROR_STOP on
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM cubitus_dimension_attribute
        WHERE id = probe_id('attribute') AND name_column = 'id' AND name_column_data_type IS NULL) THEN
        RAISE EXCEPTION 'V012 must retain legacy NameColumn with unknown authored type'; END IF;
    BEGIN
        UPDATE cubitus_dimension_attribute SET name_column_data_type = 'DefinitelyNotADataType'
            WHERE id = probe_id('attribute');
        RAISE EXCEPTION 'V012 accepted unsupported NameColumn type';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        UPDATE cubitus_dimension_attribute SET name_column = NULL, name_column_data_type = 'String'
            WHERE id = probe_id('attribute');
        RAISE EXCEPTION 'V012 accepted NameColumn type without a column';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    IF NOT EXISTS (SELECT 1 FROM cubitus_dimension_usage WHERE id = probe_id('usage') AND assl_id = 'Buyer' AND name = 'Buyer') THEN
        RAISE EXCEPTION 'V010 usage identity backfill failed'; END IF;
    IF NOT EXISTS (SELECT 1 FROM cubitus_security_permission WHERE id = probe_id('global-attribute')
        AND source_dimension_name = 'Customer' AND source_attribute_name = 'Name' AND definition_version = 0) THEN
        RAISE EXCEPTION 'V011 global binding failed'; END IF;
    IF NOT EXISTS (SELECT 1 FROM cubitus_security_permission WHERE id = probe_id('cube-attribute')
        AND source_dimension_name = 'Buyer' AND source_attribute_name = 'Name') THEN
        RAISE EXCEPTION 'V011 usage binding failed'; END IF;
    IF NOT EXISTS (SELECT 1 FROM cubitus_security_permission WHERE id = probe_id('legacy-empty-a')
        AND allowed_present AND source_dimension_name = 'Customer' AND source_attribute_name = 'Name')
       OR NOT EXISTS (SELECT 1 FROM cubitus_security_permission WHERE id = probe_id('legacy-absent-a')
        AND NOT allowed_present AND NOT denied_present AND source_dimension_name IS NULL AND source_attribute_name IS NULL) THEN
        RAISE EXCEPTION 'V011 empty/absent distinction failed'; END IF;
    IF NOT EXISTS (SELECT 1 FROM cubitus_security_member WHERE permission_id = probe_id('global-attribute')
        AND unique_name = '[Customer].[Name].&[A]]B]') THEN
        RAISE EXCEPTION 'V011 changed original member literal'; END IF;
    BEGIN
        UPDATE cubitus_security_permission SET name = 'Invalid unversioned change' WHERE id = probe_id('global-attribute');
        RAISE EXCEPTION 'permission version trigger not restored';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
END;
$$;
BEGIN;
UPDATE cubitus_dimension_usage SET name = 'Recipient' WHERE id = probe_id('usage');
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM cubitus_dimension_usage WHERE id = probe_id('usage') AND assl_id = 'Buyer' AND name = 'Recipient') THEN
        RAISE EXCEPTION 'usage name changed stable ID'; END IF;
    BEGIN
        UPDATE cubitus_dimension_usage SET assl_id = 'Redirect' WHERE id = probe_id('usage');
        RAISE EXCEPTION 'usage ID changed';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
END;
$$;
ROLLBACK;
