CREATE TABLE pull_requests (
    pr_id BIGINT PRIMARY KEY,
    repository_id BIGINT NOT NULL,
    title VARCHAR(255),
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE,
    merged_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE issues (
    issue_id BIGINT PRIMARY KEY,
    repository_id BIGINT NOT NULL,
    title VARCHAR(255),
    body TEXT,
    state VARCHAR(50),
    created_at TIMESTAMP WITH TIME ZONE
);


-- Create indices to speed up queries when filtering by repository
CREATE INDEX idx_pr_repository_id ON pull_requests(repository_id);
CREATE INDEX idx_issue_repository_id ON issues(repository_id);