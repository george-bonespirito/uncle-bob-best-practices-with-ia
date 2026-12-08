-- DE-3: o resultId já visto e, por task, se o SUCCESS já foi aplicado
-- (ADR order/0021, seção 4). Sem staging e sem SKIP LOCKED: isso é o DE-4.
-- ON DELETE CASCADE para o DELETE de orders dos testes de importação seguir válido.
CREATE TABLE enrichment_task_state (
    order_id             UUID        NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    task                 VARCHAR(16) NOT NULL,
    success_applied      BOOLEAN     NOT NULL,
    missing_master_data  BOOLEAN     NOT NULL,
    PRIMARY KEY (order_id, task)
);

CREATE TABLE applied_processing_result (
    result_id UUID        PRIMARY KEY,
    order_id  UUID        NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    task      VARCHAR(16) NOT NULL
);
