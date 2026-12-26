-- A V1 já está na main. O CHECK entra aqui, sem reescrever a migration aplicada.
-- O status do produto só pode ser ACTIVE ou INACTIVE (CONTEXT.md).
ALTER TABLE product ADD CONSTRAINT ck_product_status CHECK (status IN ('ACTIVE', 'INACTIVE'));
