ALTER TABLE jobs
    ADD COLUMN max_retries INT,
    ADD COLUMN attempt INT NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at TIMESTAMPTZ;

CREATE INDEX idx_jobs_status_next_attempt ON jobs(status, next_attempt_at);
