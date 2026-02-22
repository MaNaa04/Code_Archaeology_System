-- Add last_accessed_at column to repositories table
ALTER TABLE repositories
ADD COLUMN last_accessed_at TIMESTAMP;

-- Add comment for documentation
COMMENT ON COLUMN repositories.last_accessed_at IS 'Timestamp of last repository access (diff generation or refresh)';
