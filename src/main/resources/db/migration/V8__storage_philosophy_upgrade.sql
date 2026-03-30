-- Module 1: The Storage Philosophy — Stop duplicating Git history into PostgreSQL
-- Git is the source of truth for all code text. Postgres becomes a lightweight metadata index.

-- 1. DROP the heavy columns (anti-pattern removal)
ALTER TABLE commit_file_changes DROP COLUMN IF EXISTS diff_content;
ALTER TABLE commit_file_changes DROP COLUMN IF EXISTS diff_computed;
DROP INDEX IF EXISTS idx_diff_computed;

-- 2. ADD tsvector columns for Full-Text Search
ALTER TABLE commits ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE pull_requests ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE issues ADD COLUMN IF NOT EXISTS search_vector tsvector;

-- 3. CREATE GIN indexes (the speed engine — sub-5ms FTS queries)
CREATE INDEX IF NOT EXISTS idx_commits_fts ON commits USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_prs_fts ON pull_requests USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_issues_fts ON issues USING GIN (search_vector);

-- 4. DB triggers — auto-populate tsvector on every INSERT/UPDATE
CREATE OR REPLACE FUNCTION update_commit_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector := to_tsvector('english', COALESCE(NEW.commit_message, ''));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_commit_search_vector
    BEFORE INSERT OR UPDATE ON commits
    FOR EACH ROW EXECUTE FUNCTION update_commit_search_vector();

CREATE OR REPLACE FUNCTION update_pr_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body, '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_pr_search_vector
    BEFORE INSERT OR UPDATE ON pull_requests
    FOR EACH ROW EXECUTE FUNCTION update_pr_search_vector();

CREATE OR REPLACE FUNCTION update_issue_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body, '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_issue_search_vector
    BEFORE INSERT OR UPDATE ON issues
    FOR EACH ROW EXECUTE FUNCTION update_issue_search_vector();

-- 5. Backfill existing data so current rows are searchable immediately
UPDATE commits SET search_vector = to_tsvector('english', COALESCE(commit_message, ''));
UPDATE pull_requests SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');
UPDATE issues SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');

-- 6. Composite index for Module 4 Thread 2 (path-based commit search)
CREATE INDEX IF NOT EXISTS idx_file_changes_path_commit
    ON commit_file_changes(commit_id, new_path);
