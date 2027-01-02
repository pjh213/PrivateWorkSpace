CREATE TABLE service_connections (
    google_sub VARCHAR(255) NOT NULL,
    provider VARCHAR(16) NOT NULL,
    revision UUID NOT NULL,
    encrypted BYTEA NOT NULL,
    PRIMARY KEY (google_sub, provider)
);
