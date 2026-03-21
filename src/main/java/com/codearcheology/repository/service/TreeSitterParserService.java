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

    private static final Set<String> SKIP_DIRS = Set.of(
            "node_modules", ".git", "vendor", "dist", "build", "target", ".idea", "__pycache__"
    );

    private static final long MAX_FILE_SIZE = 150_000;
    private static final int BATCH_SIZE = 500;

    @Transactional
    public void parseHeadCommit(org.eclipse.jgit.lib.Repository gitRepo, Long repositoryId) {

        functionEntityRepository.deleteByRepositoryId(repositoryId);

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

            try (TreeWalk treeWalk = new TreeWalk(gitRepo)) {
                treeWalk.addTree(headCommit.getTree());
                treeWalk.setRecursive(true);

                List<FunctionEntity> batch = new ArrayList<>();
                int totalFunctions = 0;

                while (treeWalk.next()) {
                    String path = treeWalk.getPathString();
                    if (shouldSkip(path)) continue;

                    String ext = getExtension(path);
                    if (!universalAstParser.supportsExtension(ext)) continue;

                    ObjectLoader loader = gitRepo.open(treeWalk.getObjectId(0));
                    if (loader.getSize() > MAX_FILE_SIZE) continue;

                    String content = new String(loader.getBytes(), StandardCharsets.UTF_8);

                    List<ParsedFunction> functions = universalAstParser.parse(content, ext);

                    FileEntity fileEntity = fileCache.get(path);

                    for (ParsedFunction fn : functions) {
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
                        functionEntityRepository.saveAll(batch);
                        functionEntityRepository.flush();
                        entityManager.clear();
                        totalFunctions += batch.size();
                        batch.clear();
                    }
                }

                if (!batch.isEmpty()) {
                    functionEntityRepository.saveAll(batch);
                    functionEntityRepository.flush();
                    totalFunctions += batch.size();
                }

                log.info("HEAD-first AST parse complete: {} functions extracted", totalFunctions);
            }

        } catch (Exception e) {
            log.error("Failed HEAD-first AST parse for repository {}: {}", repositoryId, e.getMessage());
        }
    }

    public String extractFunction(String fileContent, String extension, String functionName) {
        if (fileContent == null || extension == null || functionName == null) return null;

        if (!universalAstParser.supportsExtension(extension)) return null;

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
            if (path.startsWith(dir + "/") || path.contains("/" + dir + "/")) return true;
        }
        return false;
    }

    private String getExtension(String path) {
        int dot = path.lastIndexOf('.');
        return dot > 0 ? path.substring(dot + 1).toLowerCase() : "";
    }
}
