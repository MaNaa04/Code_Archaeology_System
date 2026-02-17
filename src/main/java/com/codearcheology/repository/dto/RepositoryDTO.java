package com.codearcheology.repository.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * DTO for Repository entity (Developer A domain)
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RepositoryDTO {

    private Long id;
    private String name;
    private String url;
    private String description;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
