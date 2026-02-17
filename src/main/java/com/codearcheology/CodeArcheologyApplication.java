package com.codearcheology;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class CodeArcheologyApplication {

	public static void main(String[] args) {
		SpringApplication.run(CodeArcheologyApplication.class, args);
	}

}
