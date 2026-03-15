-- Add last_metadata_sync column to repositories table.
-- This timestamp is captured BEFORE each GitHub API fetch run so we can
-- request only the delta (items updated since the last sync) on the next refresh.
ALTER TABLE repositories
    ADD COLUMN IF NOT EXISTS last_metadata_sync TIMESTAMP;
