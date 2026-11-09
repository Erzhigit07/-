-- Open in SSMS and select RepairServiceCenter before executing.
-- Read-only teaching queries; prices in output are KZT, stored prices are integer tiyn.
IF DB_NAME() <> N'RepairServiceCenter' THROW 51100, N'Select RepairServiceCenter first.', 1;

-- 1. Find an order by its number (change the parameter).
DECLARE @order_id bigint = 1;
SELECT r.id, c.name AS client, c.phone, r.problem, r.status, r.created_at
FROM dbo.repair_orders r JOIN dbo.clients c ON c.id = r.client_id
WHERE r.id = @order_id;

-- 2. Client history, including completed and cancelled orders.
DECLARE @client_id bigint = 1;
SELECT r.id, r.created_at, r.status, t.name AS technician,
       CONVERT(decimal(38,2), v.total_minor / CONVERT(decimal(3,0),100)) AS total_kzt
FROM dbo.repair_orders r
LEFT JOIN dbo.technicians t ON t.id = r.technician_id
JOIN dbo.v_order_totals v ON v.order_id = r.id
WHERE r.client_id = @client_id ORDER BY r.id DESC;

-- 3. Optional status and technician filters; NULL means any value.
DECLARE @status nvarchar(32) = N'IN_REPAIR', @technician_id bigint = NULL;
SELECT r.id, c.name AS client, t.name AS technician, r.status, r.problem
FROM dbo.repair_orders r JOIN dbo.clients c ON c.id = r.client_id
LEFT JOIN dbo.technicians t ON t.id = r.technician_id
WHERE (@status IS NULL OR r.status = @status)
  AND (@technician_id IS NULL OR r.technician_id = @technician_id)
ORDER BY r.id DESC;

-- 4. Work, parts and total value per order, including orders with no items.
SELECT order_id,
       CONVERT(decimal(38,2), services_total_minor / CONVERT(decimal(3,0),100)) AS services_kzt,
       CONVERT(decimal(38,2), parts_total_minor / CONVERT(decimal(3,0),100)) AS parts_kzt,
       CONVERT(decimal(38,2), total_minor / CONVERT(decimal(3,0),100)) AS total_kzt
FROM dbo.v_order_totals ORDER BY order_id;

-- 5. Technician workload, including technicians with no orders.
-- Recorded repair value is not payment/revenue information.
SELECT technician_id, technician_name, total_orders, active_orders, ready_orders, closed_orders,
       CONVERT(decimal(38,2), total_minor / CONVERT(decimal(3,0),100)) AS recorded_value_kzt
FROM dbo.v_technician_workload ORDER BY active_orders DESC, technician_id;
