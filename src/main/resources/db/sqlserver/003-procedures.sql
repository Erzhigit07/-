-- Additional teaching API. Repositories may use parameterized SQL directly.
-- All amounts are integer tiyn. Callers must send trimmed Java-model-compatible text.
-- Procedures join a caller transaction using a savepoint; they never COMMIT it.
-- With XACT_ABORT ON, an uncommittable caller transaction must be rolled back by
-- the caller after THROW. Returned identities are provisional until caller COMMIT.
-- No procedure changes the selected database, creates logins, or accepts dynamic SQL.

-- dbo.usp_create_order:
-- Required: @device_type LAPTOP/DESKTOP, @manufacturer, @model, @problem,
-- @created_at exact Java ISO LocalDateTime (up to 40 UTF-16 units), @order_id OUTPUT.
-- Supply either a saved @client_id or @client_name/@client_phone for resolve-or-insert.
-- @serial_number defaults to empty; @technician_id may be NULL.
-- Creates one ACCEPTED order and its device atomically. Existing client contacts are
-- read by id; the supplied name/phone are ignored when @client_id is present.
-- OUTPUT parameter and result set: order_id; result set also contains client_id/device_id.
CREATE PROCEDURE dbo.usp_create_order
    @device_type nvarchar(max),
    @manufacturer nvarchar(max),
    @model nvarchar(max),
    @problem nvarchar(max),
    @created_at nvarchar(max),
    @order_id bigint OUTPUT,
    @client_id bigint = NULL,
    @client_name nvarchar(max) = NULL,
    @client_phone nvarchar(max) = NULL,
    @serial_number nvarchar(max) = N'',
    @technician_id bigint = NULL
AS
BEGIN
    SET NOCOUNT ON;
    SET XACT_ABORT ON;
    SET @order_id = NULL;
    DECLARE @owns_transaction bit = CASE WHEN @@TRANCOUNT = 0 THEN 1 ELSE 0 END;
    DECLARE @device_id bigint;
    DECLARE @ids TABLE (kind char(1), id bigint);
    BEGIN TRY
        IF @owns_transaction = 1 BEGIN TRANSACTION;
        ELSE SAVE TRANSACTION create_order_save;

        IF @device_type IS NULL OR @device_type COLLATE Latin1_General_100_BIN2 NOT IN (N'LAPTOP', N'DESKTOP')
            THROW 51010, N'Выберите допустимый тип устройства.', 1;
        SET @manufacturer = LTRIM(RTRIM(@manufacturer));
        SET @model = LTRIM(RTRIM(@model));
        SET @problem = LTRIM(RTRIM(@problem));
        SET @serial_number = LTRIM(RTRIM(COALESCE(@serial_number, N'')));
        IF @manufacturer IS NULL OR LEN(@manufacturer) = 0 OR DATALENGTH(@manufacturer) > 900
            THROW 51011, N'Укажите производителя: не более 450 UTF-16 символов.', 1;
        IF @model IS NULL OR LEN(@model) = 0 OR DATALENGTH(@model) > 900
            THROW 51012, N'Укажите модель: не более 450 UTF-16 символов.', 1;
        IF @problem IS NULL OR LEN(@problem) = 0
            THROW 51013, N'Укажите неисправность.', 1;
        IF DATALENGTH(@serial_number) > 900
            THROW 51014, N'Серийный номер слишком длинный.', 1;
        IF @created_at IS NULL OR LEN(LTRIM(RTRIM(@created_at))) = 0 OR DATALENGTH(@created_at) > 80
            THROW 51015, N'Передайте дату приёма в формате Java ISO LocalDateTime, до 40 символов.', 1;

        IF @client_id IS NOT NULL
        BEGIN
            IF NOT EXISTS (SELECT 1 FROM dbo.clients WITH (HOLDLOCK) WHERE id = @client_id)
                THROW 51016, N'Клиент не найден.', 1;
        END
        ELSE
        BEGIN
            SET @client_name = LTRIM(RTRIM(@client_name));
            SET @client_phone = LTRIM(RTRIM(@client_phone));
            IF @client_name IS NULL OR LEN(@client_name) = 0 OR DATALENGTH(@client_name) > 900
                THROW 51017, N'Укажите имя клиента: не более 450 UTF-16 символов.', 1;
            IF @client_phone IS NULL OR LEN(@client_phone) = 0 OR DATALENGTH(@client_phone) > 512
                THROW 51018, N'Укажите телефон клиента: не более 256 UTF-16 символов.', 1;
            DECLARE @name_key nvarchar(450) = @client_name, @phone_key nvarchar(256) = @client_phone;
            -- Lock the matching key/range until commit, including when no client exists.
            SELECT @client_id = id FROM dbo.clients WITH (UPDLOCK, HOLDLOCK)
                WHERE name = @name_key AND phone = @phone_key;
            IF @client_id IS NULL
            BEGIN
                INSERT INTO dbo.clients(name, phone)
                    OUTPUT 'C', INSERTED.id INTO @ids(kind, id)
                    VALUES (@name_key, @phone_key);
                SELECT @client_id = id FROM @ids WHERE kind = 'C';
            END;
        END;
        IF @technician_id IS NOT NULL AND NOT EXISTS
            (SELECT 1 FROM dbo.technicians WITH (HOLDLOCK) WHERE id = @technician_id)
            THROW 51019, N'Мастер не найден.', 1;

        INSERT INTO dbo.devices(type, manufacturer, model, serial_number)
            OUTPUT 'D', INSERTED.id INTO @ids(kind, id)
            VALUES (@device_type, @manufacturer, @model, @serial_number);
        SELECT @device_id = id FROM @ids WHERE kind = 'D';
        INSERT INTO dbo.repair_orders(client_id, device_id, problem, created_at, status, technician_id)
            OUTPUT 'O', INSERTED.id INTO @ids(kind, id)
            VALUES (@client_id, @device_id, @problem, @created_at, N'ACCEPTED', @technician_id);
        SELECT @order_id = id FROM @ids WHERE kind = 'O';
        IF @owns_transaction = 1 COMMIT TRANSACTION;
        SELECT @order_id AS order_id, @client_id AS client_id, @device_id AS device_id;
    END TRY
    BEGIN CATCH
        SET @order_id = NULL;
        IF @owns_transaction = 1 AND XACT_STATE() <> 0 ROLLBACK TRANSACTION;
        ELSE IF @owns_transaction = 0 AND XACT_STATE() = 1 ROLLBACK TRANSACTION create_order_save;
        THROW;
    END CATCH;
END;
GO
-- dbo.usp_assign_technician(@order_id, @expected_status, @technician_id,
--                          @expected_technician_id=NULL)
-- Both expected values are the caller's original snapshot; NULL means unassigned.
-- READY is editable, ISSUED/CANCELLED are closed. Result: order_id, status, technician_id.
CREATE PROCEDURE dbo.usp_assign_technician
    @order_id bigint,
    @expected_status nvarchar(max),
    @technician_id bigint,
    @expected_technician_id bigint = NULL
AS
BEGIN
    SET NOCOUNT ON;
    SET XACT_ABORT ON;
    DECLARE @owns_transaction bit = CASE WHEN @@TRANCOUNT = 0 THEN 1 ELSE 0 END;
    DECLARE @status nvarchar(32), @previous_technician bigint;
    DECLARE @updated TABLE (order_id bigint, status nvarchar(32), technician_id bigint);
    BEGIN TRY
        IF @owns_transaction = 1 BEGIN TRANSACTION;
        ELSE SAVE TRANSACTION assign_technician_save;
        SELECT @status = status, @previous_technician = technician_id
            FROM dbo.repair_orders WITH (UPDLOCK, HOLDLOCK) WHERE id = @order_id;
        IF @status IS NULL THROW 51020, N'Заказ не найден.', 1;
        IF @status IN (N'ISSUED', N'CANCELLED') THROW 51021, N'Нельзя назначить мастера закрытому заказу.', 1;
        IF @expected_status IS NULL OR @status COLLATE Latin1_General_100_BIN2 <> @expected_status
            OR @previous_technician <> @expected_technician_id
            OR (@previous_technician IS NULL AND @expected_technician_id IS NOT NULL)
            OR (@previous_technician IS NOT NULL AND @expected_technician_id IS NULL)
            THROW 51022, N'Заказ уже изменён. Обновите список.', 1;
        IF @technician_id IS NULL OR NOT EXISTS
            (SELECT 1 FROM dbo.technicians WITH (HOLDLOCK) WHERE id = @technician_id)
            THROW 51023, N'Выберите существующего мастера.', 1;
        UPDATE dbo.repair_orders SET technician_id = @technician_id
            OUTPUT INSERTED.id, INSERTED.status, INSERTED.technician_id INTO @updated
            WHERE id = @order_id;
        IF @owns_transaction = 1 COMMIT TRANSACTION;
        SELECT order_id, status, technician_id FROM @updated;
    END TRY
    BEGIN CATCH
        IF @owns_transaction = 1 AND XACT_STATE() <> 0 ROLLBACK TRANSACTION;
        ELSE IF @owns_transaction = 0 AND XACT_STATE() = 1 ROLLBACK TRANSACTION assign_technician_save;
        THROW;
    END CATCH;
END;
GO
-- dbo.usp_add_item(@order_id, @expected_status, @type SERVICE/PART, @name,
--                  @quantity positive INT, @unit_price_minor BIGINT tiyn, @item_id OUTPUT)
-- Result: item_id. Name and price are a snapshot, with no FK to the parts catalog.
-- Locks the parent order to serialize against status changes and rejects closed/stale orders.
CREATE PROCEDURE dbo.usp_add_item
    @order_id bigint,
    @expected_status nvarchar(max),
    @type nvarchar(max),
    @name nvarchar(max),
    @quantity int,
    @unit_price_minor bigint,
    @item_id bigint OUTPUT
AS
BEGIN
    SET NOCOUNT ON;
    SET XACT_ABORT ON;
    SET @item_id = NULL;
    DECLARE @owns_transaction bit = CASE WHEN @@TRANCOUNT = 0 THEN 1 ELSE 0 END;
    DECLARE @status nvarchar(32);
    DECLARE @ids TABLE (id bigint);
    BEGIN TRY
        IF @owns_transaction = 1 BEGIN TRANSACTION;
        ELSE SAVE TRANSACTION add_item_save;
        SELECT @status = status FROM dbo.repair_orders WITH (UPDLOCK, HOLDLOCK) WHERE id = @order_id;
        IF @status IS NULL THROW 51030, N'Заказ не найден.', 1;
        IF @status IN (N'ISSUED', N'CANCELLED') THROW 51031, N'Нельзя менять стоимость закрытого заказа.', 1;
        IF @expected_status IS NULL OR @status COLLATE Latin1_General_100_BIN2 <> @expected_status
            THROW 51032, N'Статус заказа уже изменён. Обновите карточку.', 1;
        IF @type IS NULL OR @type COLLATE Latin1_General_100_BIN2 NOT IN (N'SERVICE', N'PART')
            THROW 51033, N'Выберите работу или запчасть.', 1;
        SET @name = LTRIM(RTRIM(@name));
        IF @name IS NULL OR LEN(@name) = 0 THROW 51034, N'Укажите название позиции.', 1;
        IF @quantity IS NULL OR @quantity <= 0 THROW 51035, N'Количество должно быть больше нуля.', 1;
        IF @unit_price_minor IS NULL OR @unit_price_minor < 0
            OR @unit_price_minor > CONVERT(bigint, 9223372036854775807) / NULLIF(CONVERT(bigint, @quantity), 0)
            THROW 51036, N'Цена отрицательна или сумма позиции превышает диапазон BIGINT.', 1;
        INSERT INTO dbo.order_items(order_id, type, name, quantity, unit_price_minor)
            OUTPUT INSERTED.id INTO @ids(id)
            VALUES (@order_id, @type, @name, @quantity, @unit_price_minor);
        SELECT @item_id = id FROM @ids;
        IF @owns_transaction = 1 COMMIT TRANSACTION;
        SELECT @item_id AS item_id;
    END TRY
    BEGIN CATCH
        SET @item_id = NULL;
        IF @owns_transaction = 1 AND XACT_STATE() <> 0 ROLLBACK TRANSACTION;
        ELSE IF @owns_transaction = 0 AND XACT_STATE() = 1 ROLLBACK TRANSACTION add_item_save;
        THROW;
    END CATCH;
END;
