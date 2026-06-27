package com.codearcheology.config;

import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Configuration
@Slf4j
public class GroqConfig {

    @Value("${groq.api.key}")
    private String apiKey;

    @Value("${groq.api.url}")
    private String apiUrl;

    /**
     * Temporary startup validation — confirms groq.api.* values are resolved
     * from .env via spring-dotenv before any HTTP call is attempted.
     * Remove after B2.1 verification is complete.
     */
    @PostConstruct
    public void logGroqConfig() {
        log.info("[GroqConfig] Groq API URL resolved: {}", apiUrl);
        // Log key presence only — never log the actual key value
        log.info("[GroqConfig] Groq API Key present: {}", apiKey != null && !apiKey.isBlank() && !apiKey.equals("your_key_here"));
    }

    /**
     * Named bean — MUST be "groqWebClient" to avoid NoUniqueBeanDefinitionException
     * with the existing "githubWebClient" bean in WebClientConfig.
     * Every injection site must use @Qualifier("groqWebClient").
     */
    @Bean("groqWebClient")
    public WebClient groqWebClient() {
        // LLM inference can take 20–45 seconds for a substantive response.
        // 60s timeout is intentional — do not reduce to match the GitHub client's 15s.
        HttpClient httpClient = HttpClient.create()
                .responseTimeout(Duration.ofSeconds(60))
                .doOnConnected(conn ->
                        conn.addHandlerLast(new ReadTimeoutHandler(60, TimeUnit.SECONDS))
                                .addHandlerLast(new WriteTimeoutHandler(60, TimeUnit.SECONDS)));

        return WebClient.builder()
                .baseUrl(apiUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }
}
