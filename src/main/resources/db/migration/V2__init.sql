CREATE TABLE jobs (
    id          UUID PRIMARY KEY,
    job_type    VARCHAR(10) NOT NULL,
    payload     JSONB NOT NULL DEFAULT '{}',
    cron_expr   VARCHAR(100),
    run_at      TIMESTAMPTZ,
    status      VARCHAR(20) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE job_executions (
    id          UUID PRIMARY KEY,
    job_id      UUID NOT NULL REFERENCES jobs(id),
    worker_id   UUID,
    attempt     INT NOT NULL DEFAULT 1,
    started_at  TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    status      VARCHAR(20) NOT NULL,
    error_message TEXT
);

CREATE INDEX idx_jobs_status_run_at ON jobs(status, run_at);
CREATE INDEX idx_job_executions_worker ON job_executions(worker_id) WHERE worker_id IS NOT NULL;
