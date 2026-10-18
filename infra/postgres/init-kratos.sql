-- Separate database + role for Ory Kratos in the shared local Postgres.
-- Runs only when the postgres container is created with an empty data directory.
CREATE ROLE kratos WITH LOGIN PASSWORD 'secret';
CREATE DATABASE kratos OWNER kratos;
