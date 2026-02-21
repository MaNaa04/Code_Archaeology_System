package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.CommitType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class CommitClassificationServiceTest {

    private CommitClassificationService classificationService;

        @BeforeEach
    void setup()
    {
        classificationService= new CommitClassificationService();

    }

    @ParameterizedTest
    @CsvSource({
            "'feat(core): update parsing logic', FEATURE",
            "'fix(auth): resolve null pointer on login', BUGFIX",
            "'docs: update README with setup instructions', DOCS",
            "'refactor: extract redundant method', REFACTOR"
    })
    void testConventionalCommits(String commitMessage, CommitType expectedType) {
        assertEquals(expectedType, classificationService.classifyCommit(commitMessage));
    }


    @ParameterizedTest
    @CsvSource({
            "'fixed the nasty null pointer bug', BUGFIX",
            "'added new login endpoints', FEATURE",
            "'cleanup old deprecated code', REFACTOR",
            "'added more unit tests for parser', TEST",
            "'typo', UNKNOWN"
    })
    void testKeywordFallbackHeuristics(String commitMessage, CommitType expectedType) {
        assertEquals(expectedType, classificationService.classifyCommit(commitMessage));
    }

    @Test
    void testNullOrEmptyMessages() {
        assertEquals(CommitType.UNKNOWN, classificationService.classifyCommit(null));
        assertEquals(CommitType.UNKNOWN, classificationService.classifyCommit("   "));
    }


}
