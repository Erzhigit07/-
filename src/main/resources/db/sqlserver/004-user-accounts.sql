-- Run in the schema upgrade transaction; existing business data is preserved.
CREATE TABLE dbo.user_accounts (
    id nvarchar(36) COLLATE Latin1_General_100_BIN2 NOT NULL CONSTRAINT PK_user_accounts PRIMARY KEY,
    login nvarchar(64) COLLATE Latin1_General_100_CI_AS NOT NULL CONSTRAINT UQ_user_accounts_login UNIQUE,
    password_hash nvarchar(256) NOT NULL,
    role nvarchar(16) COLLATE Latin1_General_100_BIN2 NOT NULL,
    client_id bigint NULL CONSTRAINT FK_user_accounts_client REFERENCES dbo.clients(id),
    failed_attempts int NOT NULL CONSTRAINT DF_user_accounts_attempts DEFAULT 0,
    locked_until bigint NOT NULL CONSTRAINT DF_user_accounts_lock DEFAULT 0,
    CONSTRAINT CK_user_accounts_role CHECK(role IN (N'ADMIN',N'USER')),
    CONSTRAINT CK_user_accounts_client CHECK((role=N'ADMIN' AND client_id IS NULL) OR (role=N'USER' AND client_id IS NOT NULL)),
    CONSTRAINT CK_user_accounts_attempts CHECK(failed_attempts BETWEEN 0 AND 5),
    CONSTRAINT CK_user_accounts_lock CHECK(locked_until >= 0),
    CONSTRAINT CK_user_accounts_login CHECK(LEN(login) BETWEEN 3 AND 64)
);
CREATE UNIQUE INDEX UX_user_accounts_client ON dbo.user_accounts(client_id) WHERE client_id IS NOT NULL;
IF DATABASE_PRINCIPAL_ID(N'repair_app') IS NOT NULL
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.user_accounts TO repair_app;
