package com.codearcheology.repository.service;

import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.entity.CommitFileChange;
import com.codearcheology.repository.entity.FileEntity;
import com.codearcheology.repository.repository.CommitFileChangeRepository;
import com.codearcheology.repository.repository.FileRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class FileChangeBatchService {

    private final FileRepository fileRepository;
    private final CommitFileChangeRepository commitFileChangeRepository;
    private final EntityManager entityManager;

    private static final int BATCH_SIZE = 500;

    @Transactional
    public void saveFileChanges(Long repositoryId,
                                Commit commit,
                                List<CommitFileChange> changes,
                                Map<String, FileEntity> fileCache) {

        // 🔥 File cache passed from caller - no more reloading!
        // (Previously loaded ALL files on EVERY commit - now loaded ONCE per repository)

        List<CommitFileChange> buffer = new ArrayList<>();
        List<FileEntity> newFiles = new ArrayList<>();

        for (CommitFileChange change : changes) {

            // Resolve the actual file path (for DELETES, newPath is /dev/null, so we must use oldPath)
            String targetPath = "DELETE".equals(change.getChangeType()) ? change.getOldPath() : change.getNewPath();

            if ("/dev/null".equals(targetPath)) {
                continue;
            }

            // 🔥 Check cache instead of DB query
            FileEntity fileEntity = fileCache.get(targetPath);

            if (fileEntity == null) {
                FileEntity newFile = new FileEntity();
                newFile.setRepositoryId(repositoryId);
                newFile.setFilePath(targetPath);
                newFile.setFirstCommitId(commit.getId());
                newFile.setCreatedAt(java.time.LocalDateTime.now());

                FileEntity existing = fileCache.putIfAbsent(newFile.getFilePath(), newFile);
                if (existing == null) {
                    fileEntity = newFile;
                    newFiles.add(newFile);
                } else {
                    fileEntity = existing;
                }
            }

            // Always update last commit
            fileEntity.setLastCommitId(commit.getId());

            change.setFile(fileEntity);
            change.setCommit(commit);

            buffer.add(change);

            if (buffer.size() >= BATCH_SIZE) {
                flush(buffer, newFiles);
            }
        }

        if (!buffer.isEmpty()) {
            flush(buffer, newFiles);
        }
    }

    private void flush(List<CommitFileChange> buffer, List<FileEntity> newFiles) {

        // Batch save new files first
        if (!newFiles.isEmpty()) {
            fileRepository.saveAll(newFiles);
            fileRepository.flush();
            newFiles.clear();
        }

        commitFileChangeRepository.saveAll(buffer);
        commitFileChangeRepository.flush();

        entityManager.clear();
        buffer.clear();
    }

    @Transactional
    public void saveAllChanges(Long repositoryId,
                               List<CommitFileChange> changes,
                               Map<String, FileEntity> fileCache) {

        // Step 1: Collect new files for batch insert
        List<FileEntity> newFiles = new ArrayList<>();

        Iterator<CommitFileChange> iterator = changes.iterator();
        while (iterator.hasNext()) {
            CommitFileChange change = iterator.next();

            // Resolve the actual file path (for DELETES, newPath is /dev/null, so we must use oldPath)
            String targetPath = "DELETE".equals(change.getChangeType()) ? change.getOldPath() : change.getNewPath();

            if ("/dev/null".equals(targetPath)) {
                iterator.remove();
                continue;
            }

            FileEntity fileEntity = fileCache.get(targetPath);

            if (fileEntity == null) {
                FileEntity newFile = new FileEntity();
                newFile.setRepositoryId(repositoryId);
                newFile.setFilePath(targetPath);
                newFile.setFirstCommitId(change.getCommit().getId());
                newFile.setCreatedAt(java.time.LocalDateTime.now());

                FileEntity existing = fileCache.putIfAbsent(newFile.getFilePath(), newFile);
                if (existing == null) {
                    fileEntity = newFile;
                    newFiles.add(newFile);
                } else {
                    fileEntity = existing;
                }
            }

            fileEntity.setLastCommitId(change.getCommit().getId());

            change.setFile(fileEntity);
        }

        // Step 2: Batch save all new files
        if (!newFiles.isEmpty()) {
            fileRepository.saveAll(newFiles);
            fileRepository.flush();
        }

        // Step 3: Batch save all file changes
        commitFileChangeRepository.saveAll(changes);
        commitFileChangeRepository.flush();

        // clear persistence context to release memory after large batch
        entityManager.clear();
    }
}
