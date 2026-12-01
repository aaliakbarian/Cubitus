-- Earlier versions did not retain authored NameColumn DataType. Preserve unknown as NULL.
ALTER TABLE cubitus_dimension_attribute
    ADD COLUMN name_column_data_type text,
    ADD CONSTRAINT cubitus_name_column_data_type_requires_column
        CHECK (name_column_data_type IS NULL OR
            (name_column IS NOT NULL AND name_column_data_type IN ('String', 'Numeric', 'Integer', 'Boolean', 'Date', 'Time', 'Timestamp')));
