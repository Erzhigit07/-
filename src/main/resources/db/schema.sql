CREATE TABLE IF NOT EXISTS clients (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    phone TEXT NOT NULL,
    UNIQUE(name, phone)
);

CREATE TABLE IF NOT EXISTS devices (
    id INTEGER PRIMARY KEY,
    type TEXT NOT NULL CHECK(type IN ('LAPTOP', 'DESKTOP')),
    manufacturer TEXT NOT NULL,
    model TEXT NOT NULL,
    serial_number TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS repair_orders (
    id INTEGER PRIMARY KEY,
    client_id INTEGER NOT NULL REFERENCES clients(id),
    device_id INTEGER NOT NULL REFERENCES devices(id),
    problem TEXT NOT NULL,
    created_at TEXT NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('ACCEPTED', 'DIAGNOSTICS', 'IN_REPAIR', 'READY', 'ISSUED', 'CANCELLED'))
);
