-- Run after actual V001--V009 on a disposable empty PostgreSQL database.
\set ON_ERROR_STOP on
CREATE FUNCTION probe_id(text) RETURNS uuid LANGUAGE sql IMMUTABLE AS 'SELECT md5($1)::uuid';
BEGIN;
INSERT INTO cubitus_database (id, assl_id, name) VALUES (probe_id('db'), 'db', 'Probe');
INSERT INTO cubitus_datasource (id, database_id, assl_id, name, jdbc_url, driver_class)
VALUES (probe_id('source'), probe_id('db'), 'source', 'Source', 'jdbc:postgresql://unused/probe', 'org.postgresql.Driver');
INSERT INTO cubitus_datasource_credential
    (database_id, datasource_id, credential_type, algorithm, format_version, key_version, ciphertext, nonce, tag)
VALUES (probe_id('db'), probe_id('source'), 'PASSWORD', 'AES/GCM/NoPadding', 1, 1,
    decode('00', 'hex'), decode(repeat('00', 12), 'hex'), decode(repeat('00', 16), 'hex'));
INSERT INTO cubitus_dsv (id, database_id, assl_id, name, datasource_id)
VALUES (probe_id('dsv'), probe_id('db'), 'dsv', 'DSV', probe_id('source'));
INSERT INTO cubitus_dsv_relation (id, database_id, dsv_id, datasource_id, assl_id, relation_type, relation_name, alias)
VALUES (probe_id('relation'), probe_id('db'), probe_id('dsv'), probe_id('source'), 'relation', 'TABLE', 'physical', 'p');
INSERT INTO cubitus_dsv_column (database_id, dsv_id, relation_id, column_name)
VALUES (probe_id('db'), probe_id('dsv'), probe_id('relation'), 'id');
INSERT INTO cubitus_dimension (id, database_id, assl_id, name, dsv_id, relation_id, key_column)
VALUES (probe_id('dimension'), probe_id('db'), 'dimension', 'Customer', probe_id('dsv'), probe_id('relation'), 'id');
INSERT INTO cubitus_dimension_attribute (id, database_id, dimension_id, assl_id, name, dsv_id, relation_id, key_column, name_column, data_type)
VALUES (probe_id('attribute'), probe_id('db'), probe_id('dimension'), 'attribute', 'Name', probe_id('dsv'), probe_id('relation'), 'id', 'id', 'String');
INSERT INTO cubitus_role (id, database_id, assl_id, name) VALUES (probe_id('role'), probe_id('db'), 'role', 'Role');
INSERT INTO cubitus_security_permission (id, database_id, role_id, kind, assl_id, name, dimension_id, read_access)
VALUES (probe_id('global'), probe_id('db'), probe_id('role'), 'DIMENSION', 'global', 'Global', probe_id('dimension'), 'ALLOWED');
INSERT INTO cubitus_security_permission (id, database_id, role_id, parent_id, kind, assl_id, name, dimension_id, attribute_id, read_access, allowed_present)
VALUES (probe_id('global-attribute'), probe_id('db'), probe_id('role'), probe_id('global'), 'ATTRIBUTE', 'global-attribute', 'Global attribute',
        probe_id('dimension'), probe_id('attribute'), 'ALLOWED', true);
INSERT INTO cubitus_security_member (database_id, permission_id, set_kind, ordinal, unique_name)
VALUES (probe_id('db'), probe_id('global-attribute'), 'ALLOWED', 0, '[Customer].[Name].&[A]]B]');
INSERT INTO cubitus_role (id, database_id, assl_id, name) VALUES
    (probe_id('legacy-empty'), probe_id('db'), 'legacy-empty', 'Legacy empty'),
    (probe_id('legacy-absent'), probe_id('db'), 'legacy-absent', 'Legacy absent');
INSERT INTO cubitus_security_permission (id, database_id, role_id, kind, assl_id, name, dimension_id, read_access) VALUES
    (probe_id('legacy-empty-d'), probe_id('db'), probe_id('legacy-empty'), 'DIMENSION', 'legacy-empty-d', 'Empty dimension', probe_id('dimension'), 'ALLOWED'),
    (probe_id('legacy-absent-d'), probe_id('db'), probe_id('legacy-absent'), 'DIMENSION', 'legacy-absent-d', 'Absent dimension', probe_id('dimension'), 'ALLOWED');
INSERT INTO cubitus_security_permission (id, database_id, role_id, parent_id, kind, assl_id, name, dimension_id, attribute_id, read_access, allowed_present) VALUES
    (probe_id('legacy-empty-a'), probe_id('db'), probe_id('legacy-empty'), probe_id('legacy-empty-d'), 'ATTRIBUTE', 'legacy-empty-a', 'Empty attribute', probe_id('dimension'), probe_id('attribute'), 'ALLOWED', true),
    (probe_id('legacy-absent-a'), probe_id('db'), probe_id('legacy-absent'), probe_id('legacy-absent-d'), 'ATTRIBUTE', 'legacy-absent-a', 'Absent attribute', probe_id('dimension'), probe_id('attribute'), 'ALLOWED', false);
COMMIT;
-- The global permission above existed and committed before any cube or usage.
BEGIN;
INSERT INTO cubitus_cube (id, database_id, assl_id, name, dsv_id)
VALUES (probe_id('cube'), probe_id('db'), 'cube', 'Cube', probe_id('dsv'));
INSERT INTO cubitus_measure_group (id, database_id, cube_id, assl_id, name, datasource_id, dsv_id, fact_relation_id, grain_column)
VALUES (probe_id('group'), probe_id('db'), probe_id('cube'), 'group', 'Group', probe_id('source'), probe_id('dsv'), probe_id('relation'), 'id');
INSERT INTO cubitus_dimension_usage (id, database_id, measure_group_id, dimension_id, name, dsv_id, fact_relation_id, foreign_key, attribute_id)
VALUES (probe_id('usage'), probe_id('db'), probe_id('group'), probe_id('dimension'), 'Buyer', probe_id('dsv'), probe_id('relation'), 'id', probe_id('attribute'));
INSERT INTO cubitus_security_permission (id, database_id, role_id, kind, assl_id, name, cube_id, read_access)
VALUES (probe_id('cube-permission'), probe_id('db'), probe_id('role'), 'CUBE', 'cube-permission', 'Cube permission', probe_id('cube'), 'ALLOWED');
INSERT INTO cubitus_security_permission (id, database_id, role_id, parent_id, kind, assl_id, name, cube_id, dimension_id, usage_id, read_access)
VALUES (probe_id('cube-dimension'), probe_id('db'), probe_id('role'), probe_id('cube-permission'), 'DIMENSION', 'cube-dimension', 'Cube dimension',
        probe_id('cube'), probe_id('dimension'), probe_id('usage'), 'ALLOWED');
INSERT INTO cubitus_security_permission (id, database_id, role_id, parent_id, kind, assl_id, name, cube_id, dimension_id, attribute_id, read_access, denied_present)
VALUES (probe_id('cube-attribute'), probe_id('db'), probe_id('role'), probe_id('cube-dimension'), 'ATTRIBUTE', 'cube-attribute', 'Cube attribute',
        probe_id('cube'), probe_id('dimension'), probe_id('attribute'), 'ALLOWED', true);
INSERT INTO cubitus_security_member (database_id, permission_id, set_kind, ordinal, unique_name)
VALUES (probe_id('db'), probe_id('cube-attribute'), 'DENIED', 0, '[Buyer].[Name].&[Blocked]');
COMMIT;
