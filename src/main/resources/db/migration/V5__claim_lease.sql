-- Claim lease (ADR-0005): claimed_at records when the claim happened, turning a claim into a
-- lease. The leader's reaper reclaims jobs stuck in CLAIMED longer than meridian.lease.ttl,
-- flipping them back to SCHEDULED for re-delivery.
ALTER TABLE jobs ADD COLUMN claimed_at TIMESTAMPTZ;
-- Rows already in CLAIMED when this migration runs keep claimed_at NULL; the reaper never reclaims
-- them (NULL < cutoff is false) — unknown-age claims are safer left alone than instantly reclaimed.

CREATE INDEX idx_jobs_status_claimed_at ON jobs(status, claimed_at);
