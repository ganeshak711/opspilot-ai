CREATE TABLE IF NOT EXISTS orders (
    id        BIGSERIAL PRIMARY KEY,
    item      TEXT,
    amount    NUMERIC,
    status    TEXT DEFAULT 'CREATED',
    created_at TIMESTAMP DEFAULT now()
);
