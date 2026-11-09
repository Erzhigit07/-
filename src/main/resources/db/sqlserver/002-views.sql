-- Monetary columns below are integer tiyn, DECIMAL(38,0), NOT currency units.
-- Cast before multiplication and SUM: aggregate totals may exceed BIGINT.
-- Every order appears, including orders with no items and cancelled orders.
CREATE VIEW dbo.v_order_totals
AS
SELECT r.id AS order_id,
    COALESCE(SUM(CASE WHEN i.type = N'SERVICE' THEN CONVERT(decimal(38,0), i.unit_price_minor) * i.quantity
        ELSE CONVERT(decimal(38,0), 0) END), CONVERT(decimal(38,0), 0)) AS services_total_minor,
    COALESCE(SUM(CASE WHEN i.type = N'PART' THEN CONVERT(decimal(38,0), i.unit_price_minor) * i.quantity
        ELSE CONVERT(decimal(38,0), 0) END), CONVERT(decimal(38,0), 0)) AS parts_total_minor,
    COALESCE(SUM(CONVERT(decimal(38,0), i.unit_price_minor) * i.quantity), CONVERT(decimal(38,0), 0)) AS total_minor
FROM dbo.repair_orders r
LEFT JOIN dbo.order_items i ON i.order_id = r.id
GROUP BY r.id;
GO
-- One row per technician, also when they have no orders. Unassigned orders are not
-- attributed to a fictitious technician. Active includes READY; closed=ISSUED/CANCELLED.
-- Totals describe recorded work and parts, not payments/revenue.
CREATE VIEW dbo.v_technician_workload
AS
SELECT t.id AS technician_id, t.name AS technician_name,
    COUNT_BIG(r.id) AS total_orders,
    SUM(CONVERT(bigint, CASE WHEN r.status IN (N'ACCEPTED', N'DIAGNOSTICS', N'IN_REPAIR', N'READY') THEN 1 ELSE 0 END)) AS active_orders,
    SUM(CONVERT(bigint, CASE WHEN r.status = N'READY' THEN 1 ELSE 0 END)) AS ready_orders,
    SUM(CONVERT(bigint, CASE WHEN r.status IN (N'ISSUED', N'CANCELLED') THEN 1 ELSE 0 END)) AS closed_orders,
    COALESCE(SUM(v.services_total_minor), CONVERT(decimal(38,0), 0)) AS services_total_minor,
    COALESCE(SUM(v.parts_total_minor), CONVERT(decimal(38,0), 0)) AS parts_total_minor,
    COALESCE(SUM(v.total_minor), CONVERT(decimal(38,0), 0)) AS total_minor
FROM dbo.technicians t
LEFT JOIN dbo.repair_orders r ON r.technician_id = t.id
LEFT JOIN dbo.v_order_totals v ON v.order_id = r.id
GROUP BY t.id, t.name;
