// Owns the database schema: Flyway migrations in src/main/resources/db/migration.
// The API runs them at runtime; the worker only uses them in tests.
plugins {
	`java-library`
}
