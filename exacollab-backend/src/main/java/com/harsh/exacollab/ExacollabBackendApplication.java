package com.harsh.exacollab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ExacollabBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(ExacollabBackendApplication.class, args);
	}

}
