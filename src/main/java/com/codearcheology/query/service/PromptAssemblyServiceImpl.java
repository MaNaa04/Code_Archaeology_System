package com.codearcheology.query.service;

import com.codearcheology.context.dto.ContextQuery;
import com.codearcheology.context.dto.ContextResult;
import com.codearcheology.context.dto.ScoredCommit;
import com.codearcheology.context.service.ContextBuilderService;
import com.codearcheology.query.client.GroqApiClient;
import com.codearcheology.query.dto.Message;
import com.codearcheology.query.dto.QueryRequest;
import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.service.CommitService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * B2.2 — The orchestration hub of the query pipeline.
 *
 * <p>This class does three things in sequence:
 * <ol>
 *   <li>Translates {@link QueryRequest} → {@link ContextQuery} and calls
 *       {@link ContextBuilderService#buildContext} to search for relevant commits</li>
 *   <li>Calls {@link CommitService#getHotspots} for repository-wide churn data</li>
 *   <li>Assembles a curated {@code List<Message>} (system + user) and sends it
 *       to {@link GroqApiClient#sendPrompt}</li>
 * </ol>
 *
 * <p>Both ContextBuilderService and CommitService are <strong>synchronous blocking</strong>
 * calls (JPA/JGit). The reactive boundary is handled with
 * {@code Mono.fromCallable + Schedulers.boundedElastic()} to avoid blocking
 * the Netty event loop.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class PromptAssemblyServiceImpl implements PromptAssemblyService {

    private final ContextBuilderService contextBuilderService;
    private final CommitService commitService;
    private final GroqApiClient groqApiClient;

    /** Max enriched commits shown in the "RECENT COMMITS" section. */
    private static final int MAX_RECENT_COMMITS = 5;

    /** Max enriched commits shown in the "RELEVANT CODE EVIDENCE" section. */
    private static final int MAX_EVIDENCE_COMMITS = 3;

    /** Max hotspot files shown. */
    private static final int MAX_HOTSPOTS = 10;

    private static final String SYSTEM_PROMPT =
            "You are a code archaeology assistant. You analyze Git history, " +
            "commit patterns, and source code changes to answer questions about " +
            "a software repository. You reason strictly from the evidence provided " +
            "— commits, pull requests, file change patterns, and hotspot data. " +
            "You do not use general knowledge about libraries or frameworks unless " +
            "it directly supports interpreting the provided evidence. " +
            "When evidence is insufficient to answer confidently, say so explicitly. " +
            "Be specific: cite commit SHAs, file paths, and author names " +
            "when they are relevant to the answer.";

    @Override
    public Mono<String> assemble(QueryRequest request) {
        return Mono.fromCallable(() -> {
            log.info("[PromptAssembly] Starting assembly for repoId={}, question='{}'",
                    request.getRepositoryId(), request.getUserQuestion());

            // Step 1 — Translate QueryRequest → ContextQuery and search
            ContextQuery contextQuery = ContextQuery.builder()
                    .keywords(request.getKeywords())
                    .filePaths(request.getFilePaths())
                    .searchStrings(request.getSearchStrings())
                    .build();

            ContextResult context = contextBuilderService.buildContext(
                    request.getRepositoryId(), contextQuery
            );
            log.info("[PromptAssembly] Context built: {} enriched commits, {} total candidates",
                    context.getEnrichedCommits() != null ? context.getEnrichedCommits().size() : 0,
                    context.getTotalCandidatesScanned());

            // Step 2 — Fetch repository-wide hotspot data
            List<HotspotDTO> hotspots = commitService.getHotspots(
                    request.getRepositoryId()
            );
            log.info("[PromptAssembly] Fetched {} hotspots", hotspots != null ? hotspots.size() : 0);

            // Step 3 — Build the prompt messages
            List<Message> messages = buildMessages(context, hotspots, request.getUserQuestion());
            log.debug("[PromptAssembly] Built {} messages, sending to Groq", messages.size());

            return messages;
        })
        .subscribeOn(Schedulers.boundedElastic())  // offload blocking IO to elastic pool
        .flatMap(messages -> groqApiClient.sendPrompt(messages));
    }

    // ────────────────────────────────────────────────────────────
    //  Prompt formatting — builds the two-message conversation
    // ────────────────────────────────────────────────────────────

    /**
     * Builds exactly two {@link Message} objects:
     * <ul>
     *   <li>A "system" message that tells Groq who it is</li>
     *   <li>A "user" message containing curated evidence + the question</li>
     * </ul>
     */
    private List<Message> buildMessages(ContextResult context,
                                        List<HotspotDTO> hotspots,
                                        String userQuestion) {
        Message systemMessage = Message.builder()
                .role("system")
                .content(SYSTEM_PROMPT)
                .build();

        Message userMessage = Message.builder()
                .role("user")
                .content(buildUserPrompt(context, hotspots, userQuestion))
                .build();

        return List.of(systemMessage, userMessage);
    }

    /**
     * Assembles the user prompt with three sections:
     * RECENT COMMITS, HOTSPOT FILES, RELEVANT CODE EVIDENCE,
     * followed by the user's actual question.
     *
     * <p>Token budget is enforced by capping list sizes and excluding
     * raw diff content / full function bodies.
     */
    private String buildUserPrompt(ContextResult context,
                                   List<HotspotDTO> hotspots,
                                   String userQuestion) {
        StringBuilder sb = new StringBuilder();

        sb.append("=== REPOSITORY EVIDENCE ===\n\n");

        // ── Section 1: Recent Commits (top 5) ──
        appendRecentCommits(sb, safeEnrichedCommits(context));

        // ── Section 2: Hotspot Files (top 10) ──
        appendHotspots(sb, hotspots);

        // ── Section 3: Relevant Code Evidence (top 3) ──
        appendCodeEvidence(sb, safeEnrichedCommits(context));

        // ── The actual question ──
        sb.append("=== USER QUESTION ===\n");
        sb.append(userQuestion).append("\n");

        return sb.toString();
    }

    /**
     * RECENT COMMITS section — shows the top 5 enriched commits
     * with their changed file paths (no diff content).
     */
    private void appendRecentCommits(StringBuilder sb,
                                     List<ContextResult.CommitContext> enrichedCommits) {
        sb.append("RECENT COMMITS (top 5):\n");

        if (enrichedCommits.isEmpty()) {
            sb.append("No commit data available.\n\n");
            return;
        }

        int limit = Math.min(MAX_RECENT_COMMITS, enrichedCommits.size());
        for (int i = 0; i < limit; i++) {
            ContextResult.CommitContext cc = enrichedCommits.get(i);
            ScoredCommit sc = cc.getCommit();

            // SHA shortened to first 8 chars
            String shortSha = truncateSha(sc.getCommitHash());

            // Collect changed file paths from diffs (no diff content)
            String changedFiles = formatChangedFiles(cc.getDiffs());

            sb.append("- [").append(shortSha).append("] ")
              .append(sc.getCommitMessage())
              .append(" — ").append(sc.getAuthorName())
              .append(" (").append(sc.getCommitDate()).append(")\n")
              .append("  Changed files: ").append(changedFiles).append("\n");
        }
        sb.append("\n");
    }

    /**
     * HOTSPOT FILES section — shows the top 10 most-changed files
     * with their change counts.
     */
    private void appendHotspots(StringBuilder sb, List<HotspotDTO> hotspots) {
        sb.append("HOTSPOT FILES (most changed):\n");

        if (hotspots == null || hotspots.isEmpty()) {
            sb.append("No hotspot data available.\n\n");
            return;
        }

        int limit = Math.min(MAX_HOTSPOTS, hotspots.size());
        for (int i = 0; i < limit; i++) {
            HotspotDTO h = hotspots.get(i);
            sb.append("- ").append(h.getFilePath())
              .append(" (").append(h.getChangeCount()).append(" changes)\n");
        }
        sb.append("\n");
    }

    /**
     * RELEVANT CODE EVIDENCE section — shows the top 3 enriched commits
     * with function names only (no source code bodies).
     */
    private void appendCodeEvidence(StringBuilder sb,
                                    List<ContextResult.CommitContext> enrichedCommits) {
        sb.append("RELEVANT CODE EVIDENCE:\n");

        if (enrichedCommits.isEmpty()) {
            sb.append("No commit data available.\n\n");
            return;
        }

        int limit = Math.min(MAX_EVIDENCE_COMMITS, enrichedCommits.size());
        for (int i = 0; i < limit; i++) {
            ContextResult.CommitContext cc = enrichedCommits.get(i);
            ScoredCommit sc = cc.getCommit();

            sb.append("Commit: ").append(sc.getCommitHash())
              .append(" — ").append(sc.getCommitMessage()).append("\n");

            // Function names only — no source code bodies
            String functionNames = formatFunctionNames(cc.getFunctions());
            sb.append("Functions touched: ").append(functionNames).append("\n\n");
        }
    }

    // ────────────────────────────────────────────────────────────
    //  Null-safe helpers
    // ────────────────────────────────────────────────────────────

    /**
     * Returns enrichedCommits from context, or empty list if null.
     * Prevents NullPointerException when repository has no commits.
     */
    private List<ContextResult.CommitContext> safeEnrichedCommits(ContextResult context) {
        if (context == null || context.getEnrichedCommits() == null) {
            return Collections.emptyList();
        }
        return context.getEnrichedCommits();
    }

    /**
     * Joins file paths from diffs into a comma-separated string.
     * Uses newPath (the file after the change), falls back to oldPath for deletes.
     */
    private String formatChangedFiles(List<ContextResult.FileDiff> diffs) {
        if (diffs == null || diffs.isEmpty()) {
            return "none";
        }
        return diffs.stream()
                .map(d -> d.getNewPath() != null ? d.getNewPath() : d.getOldPath())
                .collect(Collectors.joining(", "));
    }

    /**
     * Joins function names into a comma-separated string.
     * Only names — no source code bodies included.
     */
    private String formatFunctionNames(List<ContextResult.FunctionSnippet> functions) {
        if (functions == null || functions.isEmpty()) {
            return "none";
        }
        return functions.stream()
                .map(ContextResult.FunctionSnippet::getFunctionName)
                .collect(Collectors.joining(", "));
    }

    /**
     * Truncates a commit SHA to 8 characters for readability.
     */
    private String truncateSha(String sha) {
        if (sha == null || sha.length() <= 8) {
            return sha != null ? sha : "unknown";
        }
        return sha.substring(0, 8);
    }
}
