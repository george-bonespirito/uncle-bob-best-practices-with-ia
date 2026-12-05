-- Migração V5 (ADR order/0004, revisão 2026-10-04): libera o reenvio de arquivo
-- cujo lote terminou em FAILED, sem apagar o histórico da falha.
--
-- Uma coluna `active_fingerprint` guarda o Import Fingerprint enquanto o lote
-- bloqueia reenvio (status diferente de FAILED). Fica NULL quando o lote vai a
-- FAILED, de modo que NULL não colide no UNIQUE e cabem quantos lotes FAILED
-- forem necessários por arquivo, com no máximo um lote que bloqueia.
-- O CHECK amarra active_fingerprint ao status: lote FAILED com fingerprint ativo,
-- ou lote que bloqueia com active_fingerprint nulo ou diferente do file_fingerprint,
-- são recusados pelo banco.
ALTER TABLE import_batches ADD COLUMN active_fingerprint VARCHAR(64);
UPDATE import_batches SET active_fingerprint = file_fingerprint WHERE status <> 'FAILED';
ALTER TABLE import_batches ADD CONSTRAINT uq_import_batches_active_fingerprint UNIQUE (active_fingerprint);
ALTER TABLE import_batches ADD CONSTRAINT ck_import_batches_active_fingerprint CHECK (
    (status = 'FAILED' AND active_fingerprint IS NULL)
    OR (status <> 'FAILED' AND active_fingerprint IS NOT NULL AND active_fingerprint = file_fingerprint)
);
ALTER TABLE import_batches DROP CONSTRAINT uq_import_batches_file_fingerprint;
