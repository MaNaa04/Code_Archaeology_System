-- Create analysis tables (Developer B domain)

CREATE TABLE IF NOT EXISTS analyses (
    id BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL,
    type VARCHAR(100) NOT NULL,
    result TEXT,
    status VARCHAR(50) NOT NULL,
    started_at TIMESTAMP,
    completed_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_analyses_repository FOREIGN KEY (repository_id)
        REFERENCES repositories(id) ON DELETE CASCADE
);

-- Create indexes for better query performance
CREATE INDEX idx_analyses_repository_id ON analyses(repository_id);
CREATE INDEX idx_analyses_status ON analyses(status);
CREATE INDEX idx_analyses_type ON analyses(type);
CREATE INDEX idx_analyses_created_at ON analyses(created_at);
