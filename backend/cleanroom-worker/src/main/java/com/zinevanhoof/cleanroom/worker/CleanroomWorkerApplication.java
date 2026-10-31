package com.zinevanhoof.cleanroom.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CleanroomWorkerApplication {

	public static void main(String[] args) {
		SpringApplication.run(CleanroomWorkerApplication.class, args);
	}

}
