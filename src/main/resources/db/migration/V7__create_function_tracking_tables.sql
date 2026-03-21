

-- Table 1: function_entities (The identity of the function)
CREATE TABLE function_entities (
    id BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    file_id BIGINT NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    name VARCHAR(512) NOT NULL,
    signature TEXT NOT NULL,
    language VARCHAR(50) NOT NULL, -- e.g., 'JAVA', 'PYTHON'
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    
    -- Ensure we don't duplicate the same function in the same file
    CONSTRAINT uq_function_identity UNIQUE (repository_id, file_id, signature)
);

-- Indexes for fast AI querying
CREATE INDEX idx_function_entities_repo ON function_entities(repository_id);
CREATE INDEX idx_function_entities_file ON function_entities(file_id);

-- Table 2: commit_function_changes (The lifecycle events)
CREATE TABLE commit_function_changes (
    id BIGSERIAL PRIMARY KEY,
    commit_id BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    function_id BIGINT NOT NULL REFERENCES function_entities(id) ON DELETE CASCADE,
    change_type VARCHAR(50) NOT NULL, -- ADDED, MODIFIED, DELETED, RENAMED
    
    -- AST Metadata for Developer B
    start_line INT,
    end_line INT,
    cyclomatic_complexity INT,
    
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Indexes for fast joins when looking up commit history
CREATE INDEX idx_commit_function_changes_commit ON commit_function_changes(commit_id);
CREATE INDEX idx_commit_function_changes_function ON commit_function_changes(function_id);