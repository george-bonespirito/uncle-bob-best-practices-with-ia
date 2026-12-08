-- DE-4 (ADR order/0021, seções 1 e 5, revisão de 2026-12-05).
-- A fila guarda o JSON neutro e o envelope. Falha depois da staging fica
-- na própria linha (Failed Update Event), sem DLT.
-- item_write_mark suja o Order quando só um item muda: o Hibernate não
-- incrementa o @Version do agregado nesse caso, e as tasks se apagam.

ALTER TABLE orders ADD COLUMN item_write_mark BIGINT NOT NULL DEFAULT 0;

CREATE TABLE order_update_event (
    result_id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    step_type VARCHAR(16) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    failure_reason VARCHAR(64),
    attempt INTEGER NOT NULL,
    occurred_at TIMESTAMP NOT NULL,
    payload TEXT,
    line_status VARCHAR(16) NOT NULL,
    apply_attempts INTEGER NOT NULL,
    failure_detail VARCHAR(500)
);

CREATE INDEX order_update_event_pending ON order_update_event (line_status, occurred_at);
