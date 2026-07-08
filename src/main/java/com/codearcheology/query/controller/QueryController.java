package com.codearcheology.query.controller;

import com.codearcheology.query.dto.QueryRequest;
import com.codearcheology.query.service.PromptAssemblyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Thin HTTP endpoint for testing the B2.2 prompt assembly pipeline
 * in isolation — before Kafka (B2.3) and SSE (B2.4) are wired up.
 *
 * <p>Usage:
 * <pre>
 *   POST /api/query/ask
 *   Content-Type: application/json
 *
 *   {
 *     "repositoryId": 1,
 *     "userQuestion": "Why does the auth module keep breaking?",
 *     "keywords": ["auth", "authentication"],
 *     "filePaths": [],
 *     "searchStrings": []
 *   }
 * </pre>
 *
 * @deprecated Superseded by {@link ChatController} (B2.4) for production use.
 *             Retained for direct pipeline testing without Kafka/SSE.
 */
@Deprecated
@RestController
@RequestMapping("/api/query")
@Slf4j
@RequiredArgsConstructor
public class QueryController {

    private final PromptAssemblyService promptAssemblyService;

    /**
     * Accepts a query request and returns the Groq-generated answer.
     *
     * @param request the query containing repositoryId, userQuestion, and search hints
     * @return the AI-generated answer string, or 502 if Groq is unreachable
     */
    @PostMapping("/ask")
    public Mono<ResponseEntity<String>> ask(@RequestBody QueryRequest request) {
        log.info("Query received for repoId={}, question={}",
                request.getRepositoryId(), request.getUserQuestion());

        return promptAssemblyService.assemble(request)
                .map(ResponseEntity::ok)
                .onErrorReturn(ResponseEntity.status(502).body("Groq unavailable"));
    }
}
