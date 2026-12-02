# =============================================================================
# Imagens de toolchain `dev` e `qa` (ADR docs/adr/0006), num Dockerfile só.
# O BuildKit (ADR-037 do infra) escolhe o estágio com `--opt target`.
# No PR o pipeline pede só `target=qa`, que inclui `cache` e `dev`.
# Não há ARG DEV_IMAGE nem tag `latest`.
#
# Base JDK 21 Temurin — não a imagem oficial do gradle, que declara VOLUME
# /home/gradle/.gradle (o que um RUN grava ali não vira camada). O
# GRADLE_USER_HOME fica em /opt/gradle-home, fora de qualquer VOLUME.
#
# Contrato: no commit em que a imagem foi construída, `cd app && ./gradlew check
# --offline` passa dentro da `dev`. O estágio `cache` roda o `check` (online)
# para baixar o Gradle 8.10.2 e resolver as dependências dos 6 módulos; o
# estágio `dev` copia só esse cache, sem o source nem os outputs.
#
# Base fixada por digest (manifest multi-arch). A base atual é Ubuntu 26.04,
# que já traz o usuário `ubuntu` (uid 1000). `useradd --uid 1000` falharia;
# o usuário é renomeado para `dev`.
# =============================================================================

# --- Estágio 1: esquenta o cache -------------------------------------------
FROM eclipse-temurin:21-jdk@sha256:c861c938f5ca89b5f2c22ac53d1dc270a1b029bace4fbccb6aa7966d569656d0 AS cache

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && usermod -l dev ubuntu \
    && groupmod -n dev ubuntu \
    && mkdir -p /opt/gradle-home /app \
    && chown dev:dev /opt/gradle-home /app

# WORKDIR em diretório que não existe cria /app como root. O COPY --chown
# muda o dono do que copia, não do próprio /app. O gradle, como dev, grava
# /app/.gradle (pipeline #32).
ENV GRADLE_USER_HOME=/opt/gradle-home
WORKDIR /app

# Source completo: necessário para resolver as dependências de teste e rodar o
# `check` que esquenta o cache. Não vai para a imagem final.
COPY --chown=dev:dev app/ ./

USER dev

# Baixa a distribuição do Gradle 8.10.2 (wrapper) e resolve as dependências dos
# 6 módulos rodando o MESMO comando do contrato. Assim o `check --offline` da
# imagem final passa sem rede. Resolve também a configuration `pitest` (fora do
# `check`), para o `./gradlew pitest --offline` não falhar por dependência fora
# do cache — sem rodar mutação. A configuration `pitest` vive nos subprojetos
# (não na raiz), então o alvo é `:order:dependencies`; basta um módulo.
# O check roda no cgroup do step (limit 3Gi). Daemon -Xmx512m, sem teto de
# Metaspace (160m matou o #15). Um worker, Kotlin in-process.
RUN ./gradlew check --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx512m -Dfile.encoding=UTF-8" -Dkotlin.compiler.execution.strategy=in-process --init-script gradle/ci-memory.init.gradle.kts \
    && ./gradlew :order:dependencies --configuration pitest --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx512m -Dfile.encoding=UTF-8"

# --- Estágio 2: imagem dev, sem source nem outputs --------------------------
FROM eclipse-temurin:21-jdk@sha256:c861c938f5ca89b5f2c22ac53d1dc270a1b029bace4fbccb6aa7966d569656d0 AS dev

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && usermod -l dev ubuntu \
    && groupmod -n dev ubuntu \
    && mkdir -p /app \
    && chown dev:dev /app

# Mesmo motivo do estágio cache: /app precisa nascer do dev, para um
# checkout gravável pelo uid 1000.
ENV GRADLE_USER_HOME=/opt/gradle-home
WORKDIR /app

COPY --from=cache --chown=dev:dev /opt/gradle-home /opt/gradle-home

USER dev

# --- Estágio 3: imagem qa, a dev mais o cliente psql ------------------------
# O PostgreSQL 18 não entra aqui. Roda à parte, descartável e sem volume
# (images/README.md). O `check` continua em H2.
FROM dev AS qa

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql-client \
    && rm -rf /var/lib/apt/lists/*

USER dev
