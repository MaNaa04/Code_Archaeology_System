package com.codearcheology.shared.dto;

import lombok.Data;

@Data
public class RepositoryDTO {

    private Long id;
    private String url;
    private String name;
    private String status;
    private Integer totalCommits;
}
