CREATE TABLE parts (
    id INTEGER PRIMARY KEY,
    sku TEXT NOT NULL COLLATE NOCASE UNIQUE,
    name TEXT NOT NULL,
    unit_price_minor INTEGER NOT NULL CHECK(typeof(unit_price_minor) = 'integer' AND unit_price_minor >= 0)
);

CREATE TABLE demo_data_batches (
    batch_key TEXT PRIMARY KEY,
    applied_at TEXT NOT NULL
);
