package com.codearcheology.context.service;
import com.codearcheology.analysis.ast.ParsedFunction;
import com.codearcheology.analysis.ast.UniversalAstParser;
import com.codearcheology.context.dto.ContextQuery;
import com.codearcheology.context.dto.ContextResult;
import com.codearcheology.context.dto.ScoredCommit;
import com.codearcheology.repository.service.OnDemandDiffService;
import com.codearcheology.shared.dto.CommitDiffDTO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
@Service
@Slf4j
@RequiredArgsConstructor
public class ContextBuilderService {
    private final CommitFtsSearchService ftsSearch;
    private final CommitPathSearchService pathSearch;
    private final JGitPickaxeService pickaxeSearch;
    private final ContextScoringService scoringService;
    private final OnDemandDiffService onDemandDiffService;
    private final JitFetcherService jitFetcherService;
    private final UniversalAstParser universalAstParser;
    public ContextResult buildContext(Long repositoryId, ContextQuery query) {
        long start = System.currentTimeMillis();
        // 🔥 Added logs inside the futures to prove parallel execution
        CompletableFuture<List<ScoredCommit>> ftsFuture = CompletableFuture.supplyAsync(() -> {
            log.info("[Thread-FTS] Executing ts_rank search...");
            return ftsSearch.search(repositoryId, query.getKeywords());
        });
        CompletableFuture<List<ScoredCommit>> pathFuture = CompletableFuture.supplyAsync(() -> {
            log.info("[Thread-Path] Querying for file paths...");
            return pathSearch.search(repositoryId, query.getFilePaths());
        });
        AtomicBoolean pickaxeCancelled = new AtomicBoolean(false);
        CompletableFuture<List<ScoredCommit>> pickaxeFuture = CompletableFuture.supplyAsync(() -> {
            log.info("[Thread-Pickaxe] Spinning up JGit code search...");
            return pickaxeSearch.search(repositoryId, query.getSearchStrings(), query, pickaxeCancelled);
        });
        CompletableFuture.allOf(ftsFuture, pathFuture).thenRun(() -> {
            List<ScoredCommit> ftsResults = ftsFuture.join();
            List<ScoredCommit> pathResults = pathFuture.join();
            if (scoringService.isHighConfidence(ftsResults, pathResults)) {
                pickaxeCancelled.set(true);
                pickaxeFuture.cancel(true);
                log.info("Early exit: Pickaxe cancelled (Postgres results sufficient)");
            }
        });
        List<ScoredCommit> all = new ArrayList<>();
        all.addAll(ftsFuture.join());
        all.addAll(pathFuture.join());
        try {
            all.addAll(pickaxeFuture.get(2, TimeUnit.SECONDS));
        } catch (CancellationException | TimeoutException e) {
            log.info("Pickaxe skipped or timed out");
        } catch (Exception e) {
            log.warn("Pickaxe search error: {}", e.getMessage());
        }
        ContextResult result = scoringService.scoreAndCut(repositoryId, all);
        log.info("Starting parallel JIT enrichment for {} top commits", result.getCommits().size());
        // 🔥 Fixed: Changed from synchronous for-loop to parallel stream
        List<ContextResult.CommitContext> enriched = result.getCommits().parallelStream().map(sc -> {
            try {
                CommitDiffDTO diff = onDemandDiffService.generateDiff(sc.getCommitHash());
                List<ContextResult.FileDiff> fileDiffs = diff.getFiles().stream()
                        .map(f -> ContextResult.FileDiff.builder()
                                .oldPath(f.getOldPath())
                                .newPath(f.getNewPath())
                                .changeType(f.getChangeType())
                                .diffContent(f.getDiffContent())
                                .linesAdded(f.getLinesAdded())
                                .linesDeleted(f.getLinesDeleted())
                                .build())
                        .collect(Collectors.toList());
                List<ContextResult.FunctionSnippet> functionSnippets = new ArrayList<>();
                for (ContextResult.FileDiff fd : fileDiffs) {
                    String path = fd.getNewPath();
                    if (path == null || JitFetcherService.isBlockedPath(path)) continue;

                    String content = jitFetcherService.fetchFileContent(repositoryId, sc.getCommitHash(), path);
                    if (content == null) continue;

                    String ext = "";
                    int dotIdx = path.lastIndexOf('.');
                    if (dotIdx > 0) ext = path.substring(dotIdx + 1);

                    List<ParsedFunction> parsed = universalAstParser.parse(content, ext);
                    for (ParsedFunction fn : parsed) {
                        functionSnippets.add(ContextResult.FunctionSnippet.builder()
                                .filePath(path)
                                .functionName(fn.getName())
                                .sourceCode(fn.getBodyText())
                                .build());
                    }
                }
                return ContextResult.CommitContext.builder()
                        .commit(sc)
                        .diffs(fileDiffs)
                        .functions(functionSnippets)
                        .build();
            } catch (Exception e) {
                log.warn("JIT fetch failed for commit {}: {}", sc.getCommitHash(), e.getMessage());
                return null;
            }
        }).filter(Objects::nonNull).collect(Collectors.toList());
        result.setEnrichedCommits(enriched);
        log.info("Context built in {}ms — {} candidates → {} selected, {} enriched",
                System.currentTimeMillis() - start, all.size(),
                result.getCommits().size(), enriched.size());
        return result;
    }
}