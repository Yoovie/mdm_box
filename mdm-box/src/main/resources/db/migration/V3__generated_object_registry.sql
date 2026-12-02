CREATE TABLE generated_object (
    entity_id         bigint      NOT NULL REFERENCES entity(id),
    entity_version_id bigint      NOT NULL REFERENCES entity_version(id),
    object_type       text        NOT NULL CHECK (object_type IN ('table', 'index', 'view', 'sequence')),
    object_name       text        NOT NULL CHECK (octet_length(object_name) <= 63),
    created_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (entity_id, object_name),
    UNIQUE (object_name)
);

CREATE INDEX generated_object_version_idx
    ON generated_object (entity_version_id);
