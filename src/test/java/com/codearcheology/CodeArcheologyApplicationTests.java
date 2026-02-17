package com.codearcheology;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootApplication
@EnableAsync
@EnableCaching
public class CodeArcheologyApplication {
	public static void main(String[] args) {
		SpringApplication.run(CodeArcheologyApplication.class, args);
	}
}