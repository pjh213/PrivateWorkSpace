CREATE TABLE members (
    id UUID PRIMARY KEY,
    google_sub VARCHAR(255) NOT NULL UNIQUE,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'BLOCKED')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE member_permissions (
    member_id UUID NOT NULL REFERENCES members(id) ON DELETE CASCADE,
    permission VARCHAR(32) NOT NULL CHECK (permission IN (
        'FILE_READ', 'FILE_UPLOAD', 'FILE_DELETE', 'FILE_SHARE', 'DEVICE_STATUS', 'DEVICE_WAKE'
    )),
    PRIMARY KEY (member_id, permission)
);
