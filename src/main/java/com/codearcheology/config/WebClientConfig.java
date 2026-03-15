//a configuration class to initialize the WebClient with your GitHub token securely.

package com.codearcheology.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.DefaultUriBuilderFactory;

@Configuration
public class WebClientConfig {

    @Value("${github.api.url:https://api.github.com}")
    private String githubApiUrl;

    @Value("${github.api.token}")
    private String githubToken; // This will pull from your environment variables

    @Bean
    public WebClient githubWebClient() {
        // This tells WebClient: "If I give you a full URL, don't touch the encoding."
        DefaultUriBuilderFactory factory = new DefaultUriBuilderFactory(githubApiUrl);
        factory.setEncodingMode(DefaultUriBuilderFactory.EncodingMode.NONE);

        return WebClient.builder()
                .uriBuilderFactory(factory) // Apply the custom factory (also sets the base URL — do NOT call .baseUrl()
                                            // again after this, as it would replace and discard this factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + githubToken)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github.v3+json")
                .defaultHeader(HttpHeaders.USER_AGENT, "Code-Archaeology-System/1.0")
                .build();
    }

}
