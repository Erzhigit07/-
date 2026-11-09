-- SQL Server 2016+; run only through SqlServerDatabase.initialize() in its transaction.
-- This script never creates, selects or deletes a database. All objects belong to dbo.
-- SQL Server schema version 1 is independent of SQLite PRAGMA user_version.
-- BIN2 preserves case distinctions used by Java snapshots. Java strips edge whitespace.
-- SQL Server still pads trailing U+0020 in string comparisons; raw SQL callers must use
-- the same trimmed strings as the Java model (BIN2 alone does not change this SQL rule).
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;
SET ANSI_PADDING ON;

CREATE TABLE dbo.schema_version (
    singleton_id tinyint NOT NULL CONSTRAINT PK_schema_version PRIMARY KEY,
    application nvarchar(100) COLLATE Latin1_General_100_BIN2 NOT NULL,
    version int NOT NULL,
    CONSTRAINT CK_schema_version_singleton CHECK (singleton_id = 1),
    CONSTRAINT CK_schema_version_application CHECK (application = N'kz.servicecenter'),
    CONSTRAINT CK_schema_version_positive CHECK (version > 0)
);

CREATE TABLE dbo.clients (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_clients PRIMARY KEY,
    name nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL,
    phone nvarchar(256) COLLATE Latin1_General_100_BIN2 NOT NULL,
    CONSTRAINT CK_clients_name CHECK (LEN(LTRIM(RTRIM(name))) > 0),
    CONSTRAINT CK_clients_phone CHECK (LEN(LTRIM(RTRIM(phone))) > 0)
);
-- 2*(450+256)=1412 bytes, below the SQL Server 2016+ NONCLUSTERED key limit of 1700.
-- Do not turn this into a clustered key (900 byte limit) or shorten user names to fit it.
CREATE UNIQUE NONCLUSTERED INDEX UX_clients_name_phone ON dbo.clients(name, phone);

CREATE TABLE dbo.technicians (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_technicians PRIMARY KEY,
    name nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL,
    phone nvarchar(256) COLLATE Latin1_General_100_BIN2 NOT NULL,
    specialization nvarchar(max) COLLATE Latin1_General_100_BIN2 NOT NULL,
    CONSTRAINT CK_technicians_name CHECK (LEN(LTRIM(RTRIM(name))) > 0),
    CONSTRAINT CK_technicians_phone CHECK (LEN(LTRIM(RTRIM(phone))) > 0),
    CONSTRAINT CK_technicians_specialization CHECK (LEN(LTRIM(RTRIM(specialization))) > 0)
);

CREATE TABLE dbo.devices (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_devices PRIMARY KEY,
    type nvarchar(32) COLLATE Latin1_General_100_BIN2 NOT NULL,
    manufacturer nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL,
    model nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL,
    serial_number nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL CONSTRAINT DF_devices_serial DEFAULT N'',
    CONSTRAINT CK_devices_type CHECK (type IN (N'LAPTOP', N'DESKTOP')),
    CONSTRAINT CK_devices_manufacturer CHECK (LEN(LTRIM(RTRIM(manufacturer))) > 0),
    CONSTRAINT CK_devices_model CHECK (LEN(LTRIM(RTRIM(model))) > 0)
);

CREATE TABLE dbo.repair_orders (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_repair_orders PRIMARY KEY,
    client_id bigint NOT NULL CONSTRAINT FK_orders_client REFERENCES dbo.clients(id),
    device_id bigint NOT NULL CONSTRAINT FK_orders_device REFERENCES dbo.devices(id),
    problem nvarchar(max) COLLATE Latin1_General_100_BIN2 NOT NULL,
    -- Keep the exact LocalDateTime.toString(), including up to nine fractional digits.
    created_at nvarchar(40) COLLATE Latin1_General_100_BIN2 NOT NULL,
    status nvarchar(32) COLLATE Latin1_General_100_BIN2 NOT NULL,
    technician_id bigint NULL CONSTRAINT FK_orders_technician REFERENCES dbo.technicians(id),
    CONSTRAINT CK_orders_problem CHECK (LEN(LTRIM(RTRIM(problem))) > 0),
    CONSTRAINT CK_orders_created CHECK (LEN(created_at) > 0),
    CONSTRAINT CK_orders_status CHECK (status IN (N'ACCEPTED', N'DIAGNOSTICS', N'IN_REPAIR', N'READY', N'ISSUED', N'CANCELLED'))
);
CREATE INDEX IX_orders_client ON dbo.repair_orders(client_id, id);
CREATE INDEX IX_orders_device ON dbo.repair_orders(device_id);
CREATE INDEX IX_orders_technician_status ON dbo.repair_orders(technician_id, status);
CREATE INDEX IX_orders_status ON dbo.repair_orders(status);

CREATE TABLE dbo.order_items (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_order_items PRIMARY KEY,
    order_id bigint NOT NULL CONSTRAINT FK_items_order REFERENCES dbo.repair_orders(id),
    type nvarchar(32) COLLATE Latin1_General_100_BIN2 NOT NULL,
    name nvarchar(max) COLLATE Latin1_General_100_BIN2 NOT NULL,
    quantity int NOT NULL,
    unit_price_minor bigint NOT NULL,
    CONSTRAINT CK_items_type CHECK (type IN (N'SERVICE', N'PART')),
    CONSTRAINT CK_items_name CHECK (LEN(LTRIM(RTRIM(name))) > 0),
    CONSTRAINT CK_items_quantity CHECK (quantity > 0),
    -- Division avoids BIGINT product overflow; NULLIF makes quantity=0 safe regardless
    -- of optimizer evaluation order. CK_items_quantity independently rejects zero.
    CONSTRAINT CK_items_price CHECK (unit_price_minor >= 0 AND
        unit_price_minor <= CONVERT(bigint, 9223372036854775807) / NULLIF(CONVERT(bigint, quantity), 0))
);
CREATE INDEX IX_items_order ON dbo.order_items(order_id) INCLUDE (type, quantity, unit_price_minor);

CREATE TABLE dbo.parts (
    id bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_parts PRIMARY KEY,
    -- Java allows 80 Unicode code points: up to 160 UTF-16 code units, 320 key bytes.
    sku nvarchar(160) COLLATE Latin1_General_100_BIN2 NOT NULL,
    name nvarchar(max) COLLATE Latin1_General_100_BIN2 NOT NULL,
    unit_price_minor bigint NOT NULL,
    CONSTRAINT CK_parts_sku CHECK (LEN(LTRIM(RTRIM(sku))) > 0),
    CONSTRAINT CK_parts_name CHECK (LEN(LTRIM(RTRIM(name))) > 0),
    CONSTRAINT CK_parts_price CHECK (unit_price_minor >= 0)
);
-- Canonical uppercase SKU is supplied by Part.java; do not use locale-dependent SQL UPPER.
CREATE UNIQUE INDEX UX_parts_sku ON dbo.parts(sku);

CREATE TABLE dbo.demo_data_batches (
    batch_key nvarchar(450) COLLATE Latin1_General_100_BIN2 NOT NULL CONSTRAINT PK_demo_data_batches PRIMARY KEY,
    applied_at nvarchar(40) COLLATE Latin1_General_100_BIN2 NOT NULL,
    CONSTRAINT CK_demo_batch_key CHECK (LEN(LTRIM(RTRIM(batch_key))) > 0),
    CONSTRAINT CK_demo_applied_at CHECK (LEN(applied_at) > 0)
);
