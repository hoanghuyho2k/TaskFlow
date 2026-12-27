-- Optimistic locking: Hibernate increments this on every update and rejects
-- writes based on a stale version, preventing silent lost updates.
ALTER TABLE tasks ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
