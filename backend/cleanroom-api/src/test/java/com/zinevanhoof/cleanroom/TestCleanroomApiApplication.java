package com.zinevanhoof.cleanroom;

import org.springframework.boot.SpringApplication;

public class TestCleanroomApiApplication {

	public static void main(String[] args) {
		SpringApplication.from(CleanroomApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
