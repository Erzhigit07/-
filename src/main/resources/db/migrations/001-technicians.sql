CREATE TABLE technicians (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL CHECK(length(trim(name)) > 0),
    phone TEXT NOT NULL CHECK(length(trim(phone)) > 0),
    specialization TEXT NOT NULL CHECK(length(trim(specialization)) > 0)
);

ALTER TABLE repair_orders ADD COLUMN technician_id INTEGER REFERENCES technicians(id);
