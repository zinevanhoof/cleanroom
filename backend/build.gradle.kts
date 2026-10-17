plugins {
	id("org.springframework.boot") version "4.1.1" apply false
	id("io.spring.dependency-management") version "1.1.7" apply false
	id("org.hibernate.orm") version "7.4.5.Final" apply false
	id("org.graalvm.buildtools.native") version "1.1.8" apply false
}

allprojects {
	group = "com.zinevanhoof"
	version = "0.1.0"
}

subprojects {
	plugins.withType<JavaPlugin> {
		extensions.configure<JavaPluginExtension> {
			toolchain {
				languageVersion = JavaLanguageVersion.of(25)
			}
		}

		tasks.withType<Test> {
			useJUnitPlatform()
		}
	}
}
