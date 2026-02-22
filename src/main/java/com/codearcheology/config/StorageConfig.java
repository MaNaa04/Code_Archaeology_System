package com.codearcheology.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "repo.storage")
@Data
public class StorageConfig {
    private String path = System.getProperty("user.home") + "/.code-archaeology/repos-storage";
}
