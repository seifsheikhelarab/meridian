-- Occurrence key (ADR-0001): assigned once per due fire, fixed across retries and reassignments.
-- Held on jobs (one occurrence per one-shot job; a per-fire table will replace this when cron lands)
-- and copied onto every attempt's job_executions row so completed attempts are queryable by key.
ALTER TABLE jobs ADD COLUMN occurrence_key UUID;
ALTER TABLE job_executions ADD COLUMN occurrence_key UUID;

CREATE INDEX idx_job_executions_occurrence ON job_executions(occurrence_key);
