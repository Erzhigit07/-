-- MANUAL provisioning, deliberately NOT executed by SqlServerDatabase.initialize().
-- An administrator must select the existing project database explicitly in SSMS/sqlcmd.
-- Run initialize() once as its schema owner before this file. Runtime repair_app has
-- no CREATE/ALTER/DROP permissions and cannot create a schema in a fresh database.
-- This script creates database roles only. No login/password/database is created.
-- Example membership, AFTER administrator creates/maps the intended login separately:
-- CREATE USER [service_center_user] FOR LOGIN [ExistingServiceLogin] WITH DEFAULT_SCHEMA = dbo;
-- ALTER ROLE repair_app ADD MEMBER [service_center_user];
-- CREATE USER [service_report_user] FOR LOGIN [ExistingReportLogin] WITH DEFAULT_SCHEMA = dbo;
-- ALTER ROLE repair_reporting ADD MEMBER [service_report_user];
-- Do not also assign db_owner/db_datawriter to these runtime users.
SET XACT_ABORT ON;
IF DB_ID() <= 4 THROW 51040, N'Выберите проектную БД, не системную.', 1;
IF OBJECT_ID(N'dbo.schema_version', N'U') IS NULL
    THROW 51041, N'Сначала инициализируйте проектную схему.', 1;
IF NOT EXISTS (SELECT 1 FROM dbo.schema_version
    WHERE singleton_id = 1 AND application = N'kz.servicecenter' COLLATE Latin1_General_100_BIN2 AND version = 3)
    THROW 51042, N'Неизвестная проектная схема.', 1;
BEGIN TRANSACTION;
BEGIN TRY
    IF EXISTS (SELECT 1 FROM sys.database_principals WHERE name IN (N'repair_app', N'repair_reporting') AND type <> 'R')
        THROW 51043, N'Имя проектной роли занято другим типом участника БД.', 1;
    IF DATABASE_PRINCIPAL_ID(N'repair_app') IS NULL EXEC(N'CREATE ROLE repair_app AUTHORIZATION dbo');
    IF DATABASE_PRINCIPAL_ID(N'repair_reporting') IS NULL EXEC(N'CREATE ROLE repair_reporting AUTHORIZATION dbo');
    GRANT SELECT ON OBJECT::dbo.schema_version TO repair_app;
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.user_accounts TO repair_app;
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.clients TO repair_app;
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.technicians TO repair_app;
    GRANT SELECT, INSERT ON OBJECT::dbo.devices TO repair_app;
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.repair_orders TO repair_app;
    GRANT SELECT, INSERT, DELETE ON OBJECT::dbo.order_items TO repair_app;
    GRANT SELECT, INSERT, UPDATE ON OBJECT::dbo.parts TO repair_app;
    GRANT SELECT, INSERT ON OBJECT::dbo.demo_data_batches TO repair_app;
    GRANT SELECT ON OBJECT::dbo.v_order_totals TO repair_app;
    GRANT SELECT ON OBJECT::dbo.v_technician_workload TO repair_app;
    GRANT EXECUTE ON OBJECT::dbo.usp_create_order TO repair_app;
    GRANT EXECUTE ON OBJECT::dbo.usp_assign_technician TO repair_app;
    GRANT EXECUTE ON OBJECT::dbo.usp_add_item TO repair_app;
    -- Ownership chaining permits reports without granting reads of clients' contacts.
    GRANT SELECT ON OBJECT::dbo.v_order_totals TO repair_reporting;
    GRANT SELECT ON OBJECT::dbo.v_technician_workload TO repair_reporting;
    COMMIT TRANSACTION;
END TRY
BEGIN CATCH
    IF XACT_STATE() <> 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
