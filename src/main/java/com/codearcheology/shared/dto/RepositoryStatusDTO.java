package com.codearcheology.shared.dto;

import lombok.Data;

@Data
public class RepositoryStatusDTO {

    private Long id;
    private String status;
    private Integer totalCommits;
}
