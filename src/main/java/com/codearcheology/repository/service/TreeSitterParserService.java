package com.codearcheology.repository.service;

import com.codearcheology.analysis.ast.ParsedFunction;
import com.codearcheology.analysis.ast.UniversalAstParser;
import com.codearcheology.repository.entity.FileEntity;
import com.codearcheology.repository.entity.FunctionEntity;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.FileRepository;
import com.codearcheology.repository.repository.FunctionEntityRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class TreeSitterParserService {

    private final UniversalAstParser universalAstParser;
    private final FunctionEntityRepository functionEntityRepository;
    private final FileRepository fileRepository;
    private final EntityManager entityManager;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private static final Set<String> SKIP_DIRS = Set.of(
            "node_modules", ".git", "vendor", "dist", "build", "target", ".idea", "__pycache__");

    private static final long MAX_FILE_SIZE = 150_000;
    private static final int BATCH_SIZE = 500;

    public void deleteExistingFunctions(Long repositoryId) {
        functionEntityRepository.deleteByRepositoryId(repositoryId);
    }

    public void parseHeadCommit(org.eclipse.jgit.lib.Repository gitRepo, Long repositoryId) {

        deleteExistingFunctions(repositoryId);

        try {
            ObjectId head = gitRepo.resolve("HEAD");
            if (head == null) {
                log.warn("No HEAD found for repository {}", repositoryId);
                return;
            }

            RevCommit headCommit;
            try (RevWalk revWalk = new RevWalk(gitRepo)) {
                headCommit = revWalk.parseCommit(head);
            }
            String headHash = headCommit.getName();

            Repository repoRef = entityManager.getReference(Repository.class, repositoryId);

            Map<String, FileEntity> fileCache = fileRepository.findByRepositoryId(repositoryId)
                    .stream()
                    .collect(Collectors.toMap(FileEntity::getFilePath, f -> f, (a, b) -> a));

            // 🔥 Catch ordering bugs immediately
            if (fileCache.isEmpty()) {
                log.warn("[AST] fileCache is EMPTY for repo={} — " +
                        "files not yet persisted when parseHeadCommit fired. " +
                        "Check onCommitsIngested callback placement in GitIngestionService.", repositoryId);
                return;
            }

            log.info("[AST] Starting HEAD parse for repo={}, files={}", repositoryId, fileCache.size());

            try (TreeWalk treeWalk = new TreeWalk(gitRepo)) {
                treeWalk.addTree(headCommit.getTree());
                treeWalk.setRecursive(true);

                List<FunctionEntity> batch = new ArrayList<>();
                int totalFunctions = 0;
                Set<String> functionKeys = new java.util.HashSet<>();

                while (treeWalk.next()) {
                    String path = treeWalk.getPathString();
                    if (shouldSkip(path))
                        continue;

                    String ext = getExtension(path);
                    if (!universalAstParser.supportsExtension(ext))
                        continue;

                    ObjectLoader loader = gitRepo.open(treeWalk.getObjectId(0));
                    if (loader.getSize() > MAX_FILE_SIZE)
                        continue;

                    String content = new String(loader.getBytes(), StandardCharsets.UTF_8);

                    // 🔍 DIAGNOSTIC: log path BEFORE native parse so last line before a JVM crash
                    // reveals the exact file that triggered the native tree-sitter fault.
                    log.debug("[AST] parsing: {} ({} bytes, ext={})", path, loader.getSize(), ext);
                    List<ParsedFunction> functions = universalAstParser.parse(content, ext);

                    FileEntity fileEntity = fileCache.get(path);

                    // ADD THIS GUARD — skip functions whose file wasn't tracked during ingestion
                    if (fileEntity == null) {
                        log.debug("Skipping AST parse for untracked file: {}", path);
                        continue;
                    }

                    for (ParsedFunction fn : functions) {
                        String signature = fn.getSignature() != null ? fn.getSignature() : fn.getName();
                        if (signature == null) {
                            continue;
                        }

                        String key = path + "::" + signature;
                        if (!functionKeys.add(key)) {
                            continue;
                        }

                        batch.add(FunctionEntity.builder()
                                .repository(repoRef)
                                .file(fileEntity)
                                .filePath(path)
                                .name(fn.getName())
                                .signature(fn.getSignature())
                                .language(ext.toUpperCase())
                                .startLine(fn.getStartLine())
                                .endLine(fn.getEndLine())
                                .commitHash(headHash)
                                .createdAt(LocalDateTime.now())
                                .build());
                    }

                    if (batch.size() >= BATCH_SIZE) {
                        log.info("[AST] Total functions queued for insert: {}", totalFunctions + batch.size());
                        saveBatchNative(batch);
                        log.info("[AST] Batch insert completed for {} functions", batch.size());
                        totalFunctions += batch.size();
                        batch.clear();
                    }
                }

                if (!batch.isEmpty()) {
                    log.info("[AST] Total functions queued for insert: {}", totalFunctions + batch.size());
                    saveBatchNative(batch);
                    log.info("[AST] Batch insert completed for {} functions", batch.size());
                    totalFunctions += batch.size();
                }

                log.info("HEAD-first AST parse complete: {} functions extracted", totalFunctions);
            }

        } catch (Exception e) {
            log.error("Failed HEAD-first AST parse for repository {}: {}", repositoryId, e.getMessage());
        }
    }

    private void saveBatchNative(List<FunctionEntity> batch) {
        log.info("[AST] saveBatchNative called — batch size: {}", batch.size());
        String sql = "INSERT INTO function_entities (repository_id, file_id, file_path, name, signature, language, start_line, end_line, commit_hash, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT ON CONSTRAINT uq_function_identity DO NOTHING";

        jdbcTemplate.batchUpdate(sql, new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                FunctionEntity fn = batch.get(i);
                ps.setLong(1, fn.getRepository().getId());
                ps.setLong(2, fn.getFile().getId());
                ps.setString(3, fn.getFilePath());
                ps.setString(4, fn.getName());
                ps.setString(5, fn.getSignature());
                ps.setString(6, fn.getLanguage());
                if (fn.getStartLine() != null)
                    ps.setInt(7, fn.getStartLine());
                else
                    ps.setNull(7, java.sql.Types.INTEGER);
                if (fn.getEndLine() != null)
                    ps.setInt(8, fn.getEndLine());
                else
                    ps.setNull(8, java.sql.Types.INTEGER);
                ps.setString(9, fn.getCommitHash());
                ps.setObject(10, fn.getCreatedAt());
            }

            @Override
            public int getBatchSize() {
                return batch.size();
            }
        });
    }

    public String extractFunction(String fileContent, String extension, String functionName) {
        if (fileContent == null || extension == null || functionName == null)
            return null;

        if (!universalAstParser.supportsExtension(extension))
            return null;

        List<ParsedFunction> functions = universalAstParser.parse(fileContent, extension);

        for (ParsedFunction fn : functions) {
            if (fn.getName().equals(functionName)) {
                String[] lines = fileContent.split("\n");
                int start = Math.max(0, fn.getStartLine() - 1);
                int end = Math.min(lines.length, fn.getEndLine());
                return String.join("\n", Arrays.copyOfRange(lines, start, end));
            }
        }

        return null;
    }

    private boolean shouldSkip(String path) {
        for (String dir : SKIP_DIRS) {
            if (path.startsWith(dir + "/") || path.contains("/" + dir + "/"))
                return true;
        }
        return false;
    }

    private String getExtension(String path) {
        int dot = path.lastIndexOf('.');
        return dot > 0 ? path.substring(dot + 1).toLowerCase() : "";
    }
}
