rootProject.name = "cleanroom-backend"

dependencyResolutionManagement {
	repositories {
		mavenCentral()
	}
}

include("cleanroom-api", "cleanroom-worker", "cleanroom-shared", "cleanroom-db")
