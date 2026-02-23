-- Create analysis tables for enrichment data (Developer B domain)

CREATE TABLE IF NOT EXISTS pull_requests (
    pr_id BIGINT PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title VARCHAR(255),
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE,
    merged_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS issues (
    issue_id BIGINT PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title VARCHAR(255),
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE
);

-- Create indices to speed up queries when filtering by repository
CREATE INDEX IF NOT EXISTS idx_pr_repository_id ON pull_requests(repository_id);
CREATE INDEX IF NOT EXISTS idx_issue_repository_id ON issues(repository_id);
