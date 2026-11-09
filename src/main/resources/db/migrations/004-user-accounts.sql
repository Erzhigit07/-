CREATE TABLE user_accounts (
    id TEXT PRIMARY KEY NOT NULL,
    login TEXT NOT NULL COLLATE NOCASE UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK(role IN ('ADMIN', 'USER')),
    client_id INTEGER UNIQUE REFERENCES clients(id),
    failed_attempts INTEGER NOT NULL DEFAULT 0 CHECK(failed_attempts BETWEEN 0 AND 5),
    locked_until INTEGER NOT NULL DEFAULT 0 CHECK(locked_until >= 0),
    CHECK((role='ADMIN' AND client_id IS NULL) OR (role='USER' AND client_id IS NOT NULL)),
    CHECK(length(login) BETWEEN 3 AND 64)
);
