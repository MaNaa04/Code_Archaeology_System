-- Add classification column to commits table
ALTER TABLE commits
ADD COLUMN classification VARCHAR(50);

-- Set default UNKNOWN for existing commits (backward compatibility)
UPDATE commits
SET classification = 'UNKNOWN'
WHERE classification IS NULL;

-- Add NOT NULL constraint for data integrity
ALTER TABLE commits
ALTER COLUMN classification SET NOT NULL;

-- Add comment for documentation
COMMENT ON COLUMN commits.classification IS 'Enum-based commit classification (FEATURE, BUGFIX, REFACTOR, DOCS, CHORE, TEST, UNKNOWN)';
