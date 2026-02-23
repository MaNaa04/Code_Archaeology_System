-- Create core tables for repository management (Developer A domain)

CREATE TABLE IF NOT EXISTS repositories (
   id BIGSERIAL PRIMARY KEY,
   url VARCHAR(500) UNIQUE NOT NULL,
   name VARCHAR(200) NOT NULL,
   clone_path VARCHAR(500),
   status VARCHAR(50) NOT NULL DEFAULT 'pending',
   total_commits INTEGER DEFAULT 0,
   created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   last_analyzed_at TIMESTAMP,
   last_accessed_at TIMESTAMP
);

CREATE TABLE commits(
    id BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    commit_hash VARCHAR(40) NOT NULL,
    short_hash VARCHAR(10) NOT NULL,
    author_name VARCHAR(200),
    author_email VARCHAR(200),
    committer_name VARCHAR(200),
    committer_email VARCHAR(200),
    commit_message TEXT,
    commit_date TIMESTAMP NOT NULL,
    parent_hashes TEXT,
    branch_name VARCHAR(200),
    classification VARCHAR(50) NOT NULL DEFAULT 'UNKNOWN',
    complexity_score INTEGER,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(repository_id, commit_hash)
);

CREATE INDEX idx_commits_repo_id ON commits(repository_id);
CREATE INDEX idx_commit_hash ON commits(commit_hash);
CREATE INDEX idx_commit_date ON commits(commit_date);
CREATE INDEX idx_commits_classification ON commits(classification);
CREATE INDEX idx_commits_repo_classification ON commits(repository_id, classification);

CREATE TABLE files (
    id BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    file_path VARCHAR(1000) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'active',
    first_commit_id BIGINT,
    last_commit_id BIGINT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(repository_id, file_path)
);

CREATE INDEX idx_files_repo_id ON files(repository_id);

CREATE TABLE commit_file_changes (
    id BIGSERIAL PRIMARY KEY,
    commit_id BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    file_id BIGINT NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    change_type VARCHAR(20) NOT NULL,
    old_path VARCHAR(1000),
    new_path VARCHAR(1000),
    lines_added INTEGER DEFAULT 0,
    lines_deleted INTEGER DEFAULT 0,
    diff_content TEXT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_commit_file_changes_commit ON commit_file_changes(commit_id);
CREATE INDEX idx_commit_file_changes_file ON commit_file_changes(file_id);
