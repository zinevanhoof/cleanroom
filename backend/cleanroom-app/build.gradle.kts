plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
	id("org.hibernate.orm") version "7.4.15.Final"
}

group = "com.zinevanhoof"
version = "0.1.0"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-cache")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-restclient")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework.ai:spring-ai-starter-model-openai")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation("org.duckdb:duckdb_jdbc:${libs.versions.duckdb.get()}")
	implementation("io.awspring.cloud:spring-cloud-aws-starter-s3")
	implementation("com.github.ben-manes.caffeine:caffeine")
	compileOnly("org.projectlombok:lombok")
	developmentOnly("org.springframework.boot:spring-boot-docker-compose")
	developmentOnly("org.springframework.ai:spring-ai-spring-boot-docker-compose")
	runtimeOnly("org.postgresql:postgresql")
	annotationProcessor("org.projectlombok:lombok")
	annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-cache-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.awaitility:awaitility")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testCompileOnly("org.projectlombok:lombok")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
	testAnnotationProcessor("org.projectlombok:lombok")
}

dependencyManagement {
	imports {
		mavenBom("org.springframework.ai:spring-ai-bom:${libs.versions.spring.ai.get()}")
		mavenBom("io.awspring.cloud:spring-cloud-aws-dependencies:${libs.versions.spring.cloud.aws.get()}")
	}
}

hibernate {
	enhancement {
	}
}

// DuckDB's JDBC driver loads a native library (the jobs' DuckDB sessions and the rows endpoint). Because of that
// native library, the app cannot be built as a GraalVM native image for now.
tasks.withType<Test> {
	useJUnitPlatform()
	jvmArgs("--enable-native-access=ALL-UNNAMED")
	// Three test JVMs, each with its own containers (TestcontainersConfiguration): about 23s instead of 37s for one.
	// More forks barely help, since one pipeline test class takes most of a fork's time.
	maxParallelForks = 3
	// The containers are configured from these files, so a change to them runs the tests again.
	inputs.dir("../../infra/kratos").withPropertyName("kratosConfig").withPathSensitivity(PathSensitivity.RELATIVE)
	inputs.file("../../infra/garage/garage.toml").withPropertyName("garageConfig").withPathSensitivity(PathSensitivity.NONE)
	inputs.file("../../infra/postgres/init-kratos.sql").withPropertyName("postgresInit").withPathSensitivity(PathSensitivity.NONE)
}

// The local LLM (llama-server) runs outside Docker: bootRun starts it in the background when it isn't running
// yet (infra/llm/start.sh, configured by infra/llm/llm.env) and leaves it running; stopLlm stops it.
val startLlm = tasks.register<Exec>("startLlm") {
	group = "application"
	description = "Starts the local LLM (llama-server) unless it is already running."
	commandLine(layout.projectDirectory.file("../../infra/llm/start.sh").asFile.path)
}

tasks.register<Exec>("stopLlm") {
	group = "application"
	description = "Stops the local LLM started by startLlm."
	commandLine(layout.projectDirectory.file("../../infra/llm/stop.sh").asFile.path)
}

// The placeholder detector is in the compose profile "detector" (infra/compose.yaml), since its image is built from
// gitignored training output. bootRun turns the profile on when the image exists or can be built; without it, scans
// run without the detector. SPRING_DOCKER_COMPOSE_PROFILES_ACTIVE, when set, decides instead.
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
	// A local, not a script property: the provider below must not capture the script (configuration cache).
	val detectorModel = layout.projectDirectory.file("../../detector/models/detector-qwen4b-final-nlfrdeen/detector.json").asFile
	dependsOn(startLlm)
	jvmArgs("--enable-native-access=ALL-UNNAMED")
	jvmArgumentProviders.add(CommandLineArgumentProvider {
		val log = Logging.getLogger("detector")
		val imageExists = { ->
			runCatching {
				ProcessBuilder("docker", "image", "inspect", "cleanroom-detector:latest")
					.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
					.start().waitFor() == 0
			}.getOrDefault(false)
		}
		when {
			System.getenv("SPRING_DOCKER_COMPOSE_PROFILES_ACTIVE") != null -> emptyList()
			detectorModel.exists() || imageExists() -> listOf("-Dspring.docker.compose.profiles.active=detector")
			else -> {
				log.lifecycle("Detector: no cleanroom-detector image and no detector/models, not starting it (scans run without it)")
				emptyList()
			}
		}
	})
}
