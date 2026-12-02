# =============================================================================
# Imagem de toolchain `dev` (ADR 0006). Base JDK 21 Temurin — não a imagem
# oficial do gradle, que declara VOLUME /home/gradle/.gradle (o que um RUN grava
# ali não vira camada). Aqui o GRADLE_USER_HOME fica em /opt/gradle-home, fora de
# qualquer VOLUME, então o cache de dependências vira camada de verdade.
#
# Contrato: no commit em que a imagem foi construída, `cd app && ./gradlew check
# --offline` passa dentro dela. O estágio `cache` roda o `check` (online) para
# baixar a distribuição do Gradle 8.10.2 e resolver TODAS as dependências dos 6
# módulos; o estágio final copia só esse cache, sem o source nem os outputs.
# =============================================================================

# --- Estágio 1: esquenta o cache -------------------------------------------
FROM eclipse-temurin:21-jdk AS cache

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 1000 --shell /bin/bash dev \
    && mkdir -p /opt/gradle-home \
    && chown dev:dev /opt/gradle-home

ENV GRADLE_USER_HOME=/opt/gradle-home
WORKDIR /app

# Source completo: necessário para resolver as dependências de teste e rodar o
# `check` que esquenta o cache. Não vai para a imagem final.
COPY --chown=dev:dev app/ ./

USER dev

# Baixa a distribuição do Gradle 8.10.2 (wrapper) e resolve as dependências dos
# 6 módulos rodando o MESMO comando do contrato. Assim o `check --offline` da
# imagem final passa sem rede.
RUN ./gradlew check --no-daemon

# --- Estágio 2: imagem de toolchain, sem source nem outputs -----------------
FROM eclipse-temurin:21-jdk

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 1000 --shell /bin/bash dev

ENV GRADLE_USER_HOME=/opt/gradle-home
WORKDIR /app

# Só o cache quente (dist do Gradle + dependências), fora de VOLUME.
COPY --from=cache --chown=dev:dev /opt/gradle-home /opt/gradle-home

USER dev
