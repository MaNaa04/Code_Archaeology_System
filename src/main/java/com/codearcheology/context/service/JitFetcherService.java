package com.codearcheology.context.service;
import com.codearcheology.repository.repository.RepositoryRepository;
import com.codearcheology.repository.service.TreeSitterParserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Set;
@Service
@Slf4j
@RequiredArgsConstructor
public class JitFetcherService {
    private final RepositoryRepository repositoryRepository;
    private final TreeSitterParserService treeSitterParser;
    // 🔥 Made public so OnDemandDiffService can use the exact same rules
    public static final long MAX_FILE_SIZE_BYTES = 150_000;
    public static final int MAX_LINE_LENGTH = 1_000;
    private static final Set<String> BLOCKED_PATH_SEGMENTS = Set.of(
            "node_modules", ".min.js", ".min.css", ".bundle.js",
            "vendor/", "dist/", ".lock", ".map",
            "__pycache__", ".class", ".jar", ".wasm"
    );
    public String fetchFileContent(Long repositoryId, String commitHash, String filePath) {
        if (isBlockedPath(filePath)) {
            log.warn("GUARDRAIL[Path] Blocked: {}", filePath);
            return null;
        }
        com.codearcheology.repository.entity.Repository repo =
                repositoryRepository.findById(repositoryId).orElse(null);
        if (repo == null || repo.getClonePath() == null) return null;
        File repoDir = new File(repo.getClonePath());
        if (!repoDir.exists()) return null;
        try (org.eclipse.jgit.lib.Repository gitRepo = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(repoDir).readEnvironment().build();
             RevWalk revWalk = new RevWalk(gitRepo)) {
            ObjectId commitId = gitRepo.resolve(commitHash);
            if (commitId == null) return null;
            RevCommit commit = revWalk.parseCommit(commitId);
            try (TreeWalk treeWalk = TreeWalk.forPath(gitRepo, filePath, commit.getTree())) {
                if (treeWalk == null) {
                    log.warn("File not found in commit {}: {}", commitHash.substring(0, 8), filePath);
                    return null;
                }
                ObjectLoader loader = gitRepo.open(treeWalk.getObjectId(0));
                if (loader.getSize() > MAX_FILE_SIZE_BYTES) {
                    log.warn("GUARDRAIL[Size] Blocked: {} is {} bytes (limit {})",
                            filePath, loader.getSize(), MAX_FILE_SIZE_BYTES);
                    return null;
                }
                String content = new String(loader.getBytes(), StandardCharsets.UTF_8);
                String[] lines = content.split("\n", 100);
                for (String line : lines) {
                    if (line.length() > MAX_LINE_LENGTH) {
                        log.warn("GUARDRAIL[Heuristic] Blocked: {} has line > {} chars (likely minified)",
                                filePath, MAX_LINE_LENGTH);
                        return null;
                    }
                }
                return content;
            }
        } catch (Exception e) {
            log.error("JIT fetch failed for {}:{} - {}",
                    commitHash.substring(0, Math.min(8, commitHash.length())), filePath, e.getMessage());
            return null;
        }
    }
    public String fetchFunction(Long repositoryId, String commitHash,
                                String filePath, String functionName) {
        String fullContent = fetchFileContent(repositoryId, commitHash, filePath);
        if (fullContent == null) return null;
        String ext = "";
        int dotIndex = filePath.lastIndexOf('.');
        if (dotIndex > 0) {
            ext = filePath.substring(dotIndex + 1);
        }
        return treeSitterParser.extractFunction(fullContent, ext, functionName);
    }
    public static boolean isBlockedPath(String path) {
        if (path == null) return true;
        String lower = path.toLowerCase();
        return BLOCKED_PATH_SEGMENTS.stream().anyMatch(lower::contains);
    }
}