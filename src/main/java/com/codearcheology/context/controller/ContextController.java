package com.codearcheology.context.controller;

import com.codearcheology.context.dto.ContextQuery;
import com.codearcheology.context.dto.ContextResult;
import com.codearcheology.context.service.ContextBuilderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/context")
@RequiredArgsConstructor
@Tag(name = "Context Builder", description = "AI Context Generation APIs")
public class ContextController {

    private final ContextBuilderService contextBuilderService;

    @PostMapping("/{repositoryId}/build")
    @Operation(summary = "Build AI context",
            description = "Returns top 15 scored commits + top 3 PRs for AI consumption. " +
                    "Uses three parallel search threads (FTS, Path, Pickaxe) with mathematical scoring.")
    public ResponseEntity<ContextResult> buildContext(
            @PathVariable Long repositoryId,
            @RequestBody ContextQuery query) {
        return ResponseEntity.ok(contextBuilderService.buildContext(repositoryId, query));
    }
}
