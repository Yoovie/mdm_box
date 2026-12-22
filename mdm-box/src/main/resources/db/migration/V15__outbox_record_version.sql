-- ADR-035: однозначные record_version/entity_version в outbox и публичных контрактах.
-- entity_version остаётся номером версии метамодели; record_version — номер версии записи.
ALTER TABLE outbox_event
    ADD COLUMN record_version int;

UPDATE outbox_event
SET record_version = (payload->>'version')::int
WHERE payload ? 'version'
  AND payload->>'version' ~ '^[0-9]+$';
