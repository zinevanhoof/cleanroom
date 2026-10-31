plugins {
	`java-library`
}

dependencies {
	// Only for the @Externalized annotation on event records. Non-transitive, so this module stays free of
	// spring-context/spring-tx; the apps that use these records bring Spring themselves.
	api(platform("org.springframework.modulith:spring-modulith-bom:${libs.versions.spring.modulith.get()}"))
	api("org.springframework.modulith:spring-modulith-events-api") {
		isTransitive = false
	}
}
