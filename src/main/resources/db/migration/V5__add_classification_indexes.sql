-- Add performance index for classification queries
-- Improves performance of classification-summary and filtering by type

CREATE INDEX idx_commits_classification ON commits(classification);

-- Add composite index for repository + classification (even better for analytics)
CREATE INDEX idx_commits_repo_classification ON commits(repository_id, classification);

-- Add comment
COMMENT ON INDEX idx_commits_classification IS 'Performance index for commit classification queries';
COMMENT ON INDEX idx_commits_repo_classification IS 'Composite index for repository-scoped classification analytics';
