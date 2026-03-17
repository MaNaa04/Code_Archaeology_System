package com.codearcheology.repository.controller;

import com.codearcheology.repository.service.DiffBackfillJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/DiffBackfil")
@RequiredArgsConstructor
@Slf4j
public class AdminController {

    private final DiffBackfillJob diffBackfillJob;

    @PostMapping("/backfill-diffs")
    public ResponseEntity<String> triggerDiffBackfill() {

        log.info("Manual diff backfill triggered by admin.");

        // We run this in a background thread so the HTTP request returns instantly
        CompletableFuture.runAsync(() -> {
            int processed;
            int totalProcessed = 0;

            log.info("Starting backfill loop...");

            // Keep asking for batches of 200 until the database says 0 are left
            do {
                processed = diffBackfillJob.processNextBatch();
                totalProcessed += processed;
            } while (processed > 0);

            log.info("🎉 Manual backfill complete! Total rows processed: {}", totalProcessed);
        });

        // Return a 202 Accepted status immediately
        return ResponseEntity.accepted().body("Backfill job started in the background. Check logs for progress!");
    }
}
