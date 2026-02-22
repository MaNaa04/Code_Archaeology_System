package com.codearcheology.repository.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class ContributorDTO {
    private String authorName;
    private Long commitCount;
}
