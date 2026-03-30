-- Module 2: Add aggregate line counts to commits for fast Impact Score lookups
ALTER TABLE commits ADD COLUMN IF NOT EXISTS lines_added INTEGER DEFAULT 0;
ALTER TABLE commits ADD COLUMN IF NOT EXISTS lines_deleted INTEGER DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_commits_churn
    ON commits(repository_id, lines_added, lines_deleted);
