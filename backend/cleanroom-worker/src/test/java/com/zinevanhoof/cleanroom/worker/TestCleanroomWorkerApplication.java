package com.zinevanhoof.cleanroom.worker;

import org.springframework.boot.SpringApplication;

public class TestCleanroomWorkerApplication {

	public static void main(String[] args) {
		SpringApplication.from(CleanroomWorkerApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
