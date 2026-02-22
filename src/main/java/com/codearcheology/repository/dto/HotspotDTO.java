package com.codearcheology.repository.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class HotspotDTO {
    private String filePath;
    private Long changeCount;
}
