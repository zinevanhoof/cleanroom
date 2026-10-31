-- DuckLake catalog (METADATA_SCHEMA 'ducklake'). The worker's DuckDB creates and manages the tables in it;
-- they are not mapped by JPA. Data files live in the "lake" bucket.
CREATE SCHEMA ducklake;
