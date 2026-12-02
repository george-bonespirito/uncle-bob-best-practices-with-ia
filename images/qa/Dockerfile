# =============================================================================
# Imagem de QA (ADR 0006): parte da `dev` e acrescenta o cliente psql.
# O PostgreSQL 18 NÃO entra aqui — roda em container separado, descartável e sem
# volume (ver images/README.md). O `check` continua em H2; a rodada contra
# PostgreSQL troca o datasource por variáveis de ambiente.
# =============================================================================

ARG DEV_IMAGE
FROM ${DEV_IMAGE}

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*

USER dev
