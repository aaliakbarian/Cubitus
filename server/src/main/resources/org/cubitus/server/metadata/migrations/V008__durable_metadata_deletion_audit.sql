-- Metadata changes are an audit stream and must outlive deletion of the managed Database row.
ALTER TABLE cubitus_metadata_change
    DROP CONSTRAINT cubitus_metadata_change_database_id_fkey;
