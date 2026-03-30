-- Add flag to track which file changes have had their lines added/deleted calculated
ALTER TABLE commit_file_changes ADD COLUMN IF NOT EXISTS diff_computed BOOLEAN DEFAULT FALSE;

-- Add an index so our background job can instantly find unprocessed rows
CREATE INDEX IF NOT EXISTS idx_diff_computed ON commit_file_changes(diff_computed);