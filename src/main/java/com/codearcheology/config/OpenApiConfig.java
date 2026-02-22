package com.codearcheology.config;

import io.swagger.v3.oas.models.ExternalDocumentation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI codeArchaeologyOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Code Archaeology API")
                        .description("Git Repository Intelligence & Analytics Engine - " +
                                "Analyze commit patterns, detect hotspots, track contributors, " +
                                "and gain insights into repository evolution.")
                        .version("v1.0.0")
                        .contact(new Contact()
                                .name("Code Archaeology Team")
                                .url("https://github.com/code-archaeology"))
                        .license(new License()
                                .name("MIT License")
                                .url("https://opensource.org/licenses/MIT"))
                )
                .servers(List.of(
                        new Server()
                                .url("http://localhost:8080")
                                .description("Local Development Server"),
                        new Server()
                                .url("https://api.codearchaeology.io")
                                .description("Production Server (Future)")
                ))
                .externalDocs(new ExternalDocumentation()
                        .description("Full Documentation")
                        .url("https://github.com/code-archaeology/docs"));
    }
}
