-- Enrichment Status Tracking (A2.3)
-- These columns let clients know exactly where in the enrichment pipeline
-- a repository is, without having to poll multiple endpoints.

ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_status      VARCHAR(50)  DEFAULT 'PENDING';
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_started_at  TIMESTAMP;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_completed_at TIMESTAMP;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS pr_count               INTEGER      DEFAULT 0;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS issue_count            INTEGER      DEFAULT 0;
