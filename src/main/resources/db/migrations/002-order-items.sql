CREATE TABLE order_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id INTEGER NOT NULL REFERENCES repair_orders(id),
    type TEXT NOT NULL CHECK(type IN ('SERVICE', 'PART')),
    name TEXT NOT NULL CHECK(length(trim(name)) > 0),
    quantity INTEGER NOT NULL CHECK(typeof(quantity) = 'integer' AND quantity > 0 AND quantity <= 2147483647),
    unit_price_minor INTEGER NOT NULL CHECK(typeof(unit_price_minor) = 'integer' AND unit_price_minor >= 0
        AND unit_price_minor <= 9223372036854775807 / quantity)
);

CREATE INDEX idx_order_items_order_id ON order_items(order_id);
