-- ADR-029: единая терминология составных типов.
-- shared_type -> composed_type; data_type.kind structured -> composed.

ALTER TABLE shared_type RENAME TO composed_type;
ALTER TABLE composed_type RENAME CONSTRAINT shared_type_pkey TO composed_type_pkey;

ALTER TABLE data_type DROP CONSTRAINT data_type_kind_check;
UPDATE data_type SET kind = 'composed' WHERE kind = 'structured';
ALTER TABLE data_type
    ADD CONSTRAINT data_type_kind_check CHECK (kind IN ('primitive', 'enum', 'composed'));
