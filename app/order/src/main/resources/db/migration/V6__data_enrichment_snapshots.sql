-- Migração V6 (PRD, "Modelo de dados: orders e order_items"): colunas da
-- Data Enrichment. Nulas até a task correspondente ter SUCCESS. Snapshot é
-- coluna tipada, não JSONB. partially_fulfilled não entra aqui.
ALTER TABLE orders ADD COLUMN customer_legal_name VARCHAR(200);
ALTER TABLE orders ADD COLUMN customer_document VARCHAR(20);
ALTER TABLE orders ADD COLUMN customer_default_delivery_address_id UUID;

ALTER TABLE order_items ADD COLUMN product_name VARCHAR(200);
ALTER TABLE order_items ADD COLUMN product_category VARCHAR(100);
ALTER TABLE order_items ADD COLUMN unit_price NUMERIC(19, 2);
ALTER TABLE order_items ADD COLUMN currency VARCHAR(16);
ALTER TABLE order_items ADD COLUMN fulfillment_status VARCHAR(20);
ALTER TABLE order_items ADD COLUMN not_fulfilled_reason VARCHAR(30);
