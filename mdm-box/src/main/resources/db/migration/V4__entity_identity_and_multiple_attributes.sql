ALTER TABLE entity
    ADD CONSTRAINT entity_key_prefix_unique UNIQUE (key_prefix),
    ADD CONSTRAINT entity_name_unique UNIQUE (name);

ALTER TABLE attribute
    ADD COLUMN multiple boolean NOT NULL DEFAULT false;
