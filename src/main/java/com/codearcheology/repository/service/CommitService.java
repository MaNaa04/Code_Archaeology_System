package com.codearcheology.repository.service;

import com.codearcheology.repository.dto.CommitDTO;
import com.codearcheology.repository.dto.CommitTimelineDTO;
import com.codearcheology.repository.dto.CommitTypeSummaryDTO;
import com.codearcheology.repository.dto.ContributorDTO;
import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.repository.CommitFileChangeRepository;
import com.codearcheology.repository.repository.CommitRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class CommitService {

    private final CommitRepository commitRepository;
    private final CommitFileChangeRepository commitFileChangeRepository;

    public Page<CommitDTO> getCommits(Long repoId, int page, int size) {

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(Sort.Direction.DESC, "commitDate")
        );

        return commitRepository
                .findByRepositoryId(repoId, pageable)
                .map(this::mapToDTO);
    }

    public CommitDTO getCommitByHash(String hash) {
        Commit commit = commitRepository.findByCommitHash(hash)
                .orElseThrow(() -> new RuntimeException("Commit not found: " + hash));

        return mapToDTO(commit);
    }

    public List<HotspotDTO> getHotspots(Long repoId) {
        return commitFileChangeRepository.findHotspotsByRepositoryId(repoId);
    }

    public List<CommitTimelineDTO> getTimeline(Long repoId) {
        return commitRepository.getCommitTimeline(repoId);
    }

    public List<ContributorDTO> getContributors(Long repoId) {
        return commitRepository.findTopContributors(repoId);
    }

    public List<CommitTypeSummaryDTO> getCommitTypeSummary(Long repoId) {
        return commitRepository.getCommitTypeSummary(repoId);
    }

    private CommitDTO mapToDTO(Commit commit) {
        return CommitDTO.builder()
                .id(commit.getId())
                .commitHash(commit.getCommitHash())
                .shortHash(commit.getShortHash())
                .commitMessage(commit.getCommitMessage())
                .authorName(commit.getAuthorName())
                .authorEmail(commit.getAuthorEmail())
                .committerName(commit.getCommitterName())
                .committerEmail(commit.getCommitterEmail())
                .commitDate(commit.getCommitDate())
                .parentHashes(commit.getParentHashes())
                .branchName(commit.getBranchName())
                .classification(commit.getClassification())
                .complexityScore(commit.getComplexityScore())
                .build();
    }
}
