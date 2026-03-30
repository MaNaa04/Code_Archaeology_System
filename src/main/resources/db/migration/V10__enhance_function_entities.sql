-- Module 2 Step 3: Enhance function_entities for HEAD-first AST parse

-- Make file_id nullable (HEAD parse may not have file entities for all files)
ALTER TABLE function_entities ALTER COLUMN file_id DROP NOT NULL;

-- Drop old unique constraint that depends on file_id (now nullable)
ALTER TABLE function_entities DROP CONSTRAINT IF EXISTS uq_function_identity;

-- Add columns required by HEAD-First Parse
ALTER TABLE function_entities ADD COLUMN IF NOT EXISTS file_path VARCHAR(1000);
ALTER TABLE function_entities ADD COLUMN IF NOT EXISTS start_line INTEGER;
ALTER TABLE function_entities ADD COLUMN IF NOT EXISTS end_line INTEGER;
ALTER TABLE function_entities ADD COLUMN IF NOT EXISTS commit_hash VARCHAR(40);

-- Recreate unique constraint using file_path instead of file_id
ALTER TABLE function_entities ADD CONSTRAINT uq_function_identity
    UNIQUE (repository_id, file_path, signature);

-- Indexes for HEAD parse queries
CREATE INDEX IF NOT EXISTS idx_func_entity_path ON function_entities(repository_id, file_path);
CREATE INDEX IF NOT EXISTS idx_func_entity_name ON function_entities(name);
