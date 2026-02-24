-- Join table for Commit <-> Issue (Many-to-Many)
CREATE TABLE IF NOT EXISTS commit_issues (
    id BIGSERIAL PRIMARY KEY,
    commit_id BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    issue_id BIGINT NOT NULL REFERENCES issues(issue_id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, issue_id)
);

-- Join table for Commit <-> Pull Request (Many-to-Many)
CREATE TABLE IF NOT EXISTS commit_pull_requests (
    id BIGSERIAL PRIMARY KEY,
    commit_id BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    pr_id BIGINT NOT NULL REFERENCES pull_requests(pr_id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, pr_id)
);

-- Indexes for efficient lookups
CREATE INDEX IF NOT EXISTS idx_commit_issues_commit_id ON commit_issues(commit_id);
CREATE INDEX IF NOT EXISTS idx_commit_issues_issue_id ON commit_issues(issue_id);
CREATE INDEX IF NOT EXISTS idx_commit_pull_requests_commit_id ON commit_pull_requests(commit_id);
CREATE INDEX IF NOT EXISTS idx_commit_pull_requests_pr_id ON commit_pull_requests(pr_id);