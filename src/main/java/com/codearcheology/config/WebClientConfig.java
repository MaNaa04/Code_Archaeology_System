package com.codearcheology.config;

import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.DefaultUriBuilderFactory;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.time.Duration;

@Configuration
@Slf4j
public class WebClientConfig {

    @Value("${github.api.url:https://api.github.com}")
    private String githubApiUrl;

    @Value("${github.api.token}")
    private String githubToken;

    @Bean
    public WebClient githubWebClient() {
        // Diagnostic: confirm the token value was injected from .env / env var
        if (githubToken == null || githubToken.isBlank()) {
            log.error("[WebClientConfig] GITHUB_API_TOKEN is EMPTY — all GitHub API calls will get 401. Check .env file or environment variables.");
        } else {
            String masked = githubToken.substring(0, Math.min(4, githubToken.length()))
                    + "****"
                    + githubToken.substring(Math.max(0, githubToken.length() - 4));
            log.info("[WebClientConfig] GitHub token loaded successfully: {}", masked);
        }
        // 1. Optimized Connection Pool for Parallel Processing
        ConnectionProvider provider = ConnectionProvider.builder("github-connection-pool")
                .maxConnections(100)        // ✅ INCREASED: Supports parallel workers without socket waiting
                .pendingAcquireMaxCount(-1) // ✅ ADDED: No limit on pending requests in the queue
                .maxIdleTime(Duration.ofSeconds(60))
                .maxLifeTime(Duration.ofMinutes(5))
                .pendingAcquireTimeout(Duration.ofSeconds(45))
                .evictInBackground(Duration.ofSeconds(60))
                .build();

        // 2. High-Performance HTTP Client
        HttpClient httpClient = HttpClient.create(provider)
                .compress(true)
                .keepAlive(true)
                .responseTimeout(Duration.ofSeconds(15)) // Slightly increased for massive PR bodies
                .doOnConnected(conn ->
                        conn.addHandlerLast(new ReadTimeoutHandler(15))
                                .addHandlerLast(new WriteTimeoutHandler(15)));

        // 3. GitHub-Specific URI Factory (Handling cursors)
        DefaultUriBuilderFactory factory = new DefaultUriBuilderFactory(githubApiUrl);
        factory.setEncodingMode(DefaultUriBuilderFactory.EncodingMode.NONE);

        // 4. Build the WebClient
        return WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .uriBuilderFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + githubToken)
                // Use raw mode to save GitHub-side CPU rendering time
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github.v3.raw+json")
                .defaultHeader(HttpHeaders.USER_AGENT, "Code-Archaeology-System/1.0")
                .defaultHeader(HttpHeaders.ACCEPT_ENCODING, "gzip, deflate")
                .build();
    }
}