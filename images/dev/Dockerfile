# =============================================================================
# Imagem de toolchain `dev` (ADR docs/adr/0006). Base JDK 21 Temurin — não a
# imagem oficial do gradle, que declara VOLUME /home/gradle/.gradle (o que um
# RUN grava ali não vira camada). Aqui o GRADLE_USER_HOME fica em /opt/gradle-home,
# fora de qualquer VOLUME, então o cache de dependências vira camada de verdade.
#
# Contrato: no commit em que a imagem foi construída, `cd app && ./gradlew check
# --offline` passa dentro dela. O estágio `cache` roda o `check` (online) para
# baixar a distribuição do Gradle 8.10.2 e resolver TODAS as dependências dos 6
# módulos; o estágio final copia só esse cache, sem o source nem os outputs.
#
# Base fixada por digest (manifest multi-arch): a tag `21-jdk` muda de Ubuntu
# sem aviso, e a ADR pede toolchain fixada no commit. A base atual é Ubuntu
# 26.04, que já traz o usuário `ubuntu` (uid 1000) — por isso o `useradd --uid
# 1000` falharia com "UID 1000 is not unique"; reaproveitamos o usuário
# renomeando-o para `dev`.
# =============================================================================

# --- Estágio 1: esquenta o cache -------------------------------------------
FROM eclipse-temurin:21-jdk@sha256:c861c938f5ca89b5f2c22ac53d1dc270a1b029bace4fbccb6aa7966d569656d0 AS cache

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && usermod -l dev ubuntu \
    && groupmod -n dev ubuntu \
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
# imagem final passa sem rede. Resolve também a configuration `pitest` (fora do
# `check`), para o `./gradlew pitest --offline` não falhar por dependência fora
# do cache — sem rodar mutação. A configuration `pitest` vive nos subprojetos
# (não na raiz do multi-projeto), então o alvo é `:order:dependencies`; basta um
# módulo, porque a configuration é igual nos seis (vem do build raiz).
# O check roda no mesmo cgroup do Buildah. Um worker, daemon -Xmx512m com
# Metaspace 384m (160m matou o #15) e Kotlin in-process. Sem isto o estágio
# morre como o publish/check do #12 (exit 137) ou o check do #15 (Metaspace).
RUN ./gradlew check --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx512m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=128m -XX:+UseSerialGC -Dfile.encoding=UTF-8" -Dkotlin.compiler.execution.strategy=in-process --init-script gradle/ci-memory.init.gradle.kts \
    && ./gradlew :order:dependencies --configuration pitest --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx512m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=128m -XX:+UseSerialGC -Dfile.encoding=UTF-8"

# --- Estágio 2: imagem de toolchain, sem source nem outputs -----------------
FROM eclipse-temurin:21-jdk@sha256:c861c938f5ca89b5f2c22ac53d1dc270a1b029bace4fbccb6aa7966d569656d0

RUN apt-get update \
    && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/* \
    && usermod -l dev ubuntu \
    && groupmod -n dev ubuntu

ENV GRADLE_USER_HOME=/opt/gradle-home
WORKDIR /app

# Só o cache quente (dist do Gradle + dependências), fora de VOLUME.
COPY --from=cache --chown=dev:dev /opt/gradle-home /opt/gradle-home

USER dev
