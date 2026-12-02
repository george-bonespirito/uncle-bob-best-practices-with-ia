# =============================================================================
# Imagem de QA (ADR docs/adr/0006): parte da `dev` e acrescenta o cliente psql.
# O PostgreSQL 18 NÃO entra aqui — roda em container separado, descartável e sem
# volume (ver images/README.md). O `check` continua em H2; a rodada contra
# PostgreSQL troca o datasource por variáveis de ambiente.
# =============================================================================

# Default = a dev do mesmo owner (ghcr_owner do images.yaml). O pipeline publica
# a tag `latest` além do CI_COMMIT_SHA, então este default existe de verdade.
# Fora do pipeline, o build sem `--build-arg DEV_IMAGE` usa o default em vez de
# falhar com um `FROM ${DEV_IMAGE}` vazio.
ARG DEV_IMAGE=ghcr.io/george-bonespirito/uncle-bob-dev:latest
FROM ${DEV_IMAGE}

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*

USER dev
