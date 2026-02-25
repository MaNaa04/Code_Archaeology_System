-- Create analysis tables for enrichment data (Developer B domain)

CREATE TABLE IF NOT EXISTS pull_requests (
    pr_id BIGINT PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title TEXT,
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE,
    merged_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS issues (
    id BIGSERIAL PRIMARY KEY,
    github_issue_number BIGINT NOT NULL,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title TEXT,
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_issues_repo_number UNIQUE (repository_id, github_issue_number)
);

-- Create indices to speed up queries when filtering by repository
CREATE INDEX IF NOT EXISTS idx_pr_repository_id ON pull_requests(repository_id);
CREATE INDEX IF NOT EXISTS idx_issue_repository_id ON issues(repository_id);
