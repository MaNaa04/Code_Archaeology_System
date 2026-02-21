package com.codearcheology;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
@EnableCaching
public class CodeArcheologyApplication {

	public static void main(String[] args) {
		SpringApplication.run(CodeArcheologyApplication.class, args);
	}

}
