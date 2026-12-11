-- PostgreSQL migration for durable compacted tombstone protection.
-- Safe to run multiple times against an existing exacollab database.

ALTER TABLE room_states
    ADD COLUMN IF NOT EXISTS evicted_tombstone_bloom TEXT;

