ALTER TABLE members ADD COLUMN cloud_id VARCHAR(40) UNIQUE;
ALTER TABLE members ADD COLUMN quota_gb INTEGER CHECK (quota_gb BETWEEN 1 AND 10240);
ALTER TABLE members ADD COLUMN password_ready BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE members ADD COLUMN disable_pending BOOLEAN NOT NULL DEFAULT FALSE;

-- V1 used an unnamed check. Rebuild to support both PostgreSQL and H2.
CREATE TABLE member_grants (
    member_id UUID NOT NULL REFERENCES members(id) ON DELETE CASCADE,
    permission VARCHAR(32) NOT NULL CHECK (permission IN (
        'FILE_READ', 'FILE_UPLOAD', 'FILE_DELETE', 'FILE_SHARE', 'DEVICE_STATUS', 'DEVICE_WAKE', 'CALENDAR'
    )),
    PRIMARY KEY (member_id, permission)
);
INSERT INTO member_grants SELECT member_id, permission FROM member_permissions;
DROP TABLE member_permissions;
ALTER TABLE member_grants RENAME TO member_permissions;
