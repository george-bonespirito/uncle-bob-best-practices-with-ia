# =============================================================================
# Dev/test builder — o papel real deste arquivo hoje (issue #70 + compose.yaml).
#
# A imagem de PRODUÇÃO não nasce aqui: o publish é Jib (base eclipse-temurin:21-
# jre-alpine) via .woodpecker/publish.yaml, direto no GHCR (ADR-007 + ADR-026 do
# bonespirito-cluster-k3s-infra). O cluster não tem Docker em lugar nenhum, então
# este Dockerfile serve só o loop local de compilar/testar em container.
#
# O estágio `runtime` que existia aqui foi removido: não tinha consumidor (o
# compose só usa `target: builder`; o Woodpecker usa Jib), duplicava a base do
# Jib (dois lugares pra definir a mesma imagem = drift) e o HEALTHCHECK apontava
# /actuator/health sem spring-boot-starter-actuator nas dependências — ou seja,
# um container sempre "unhealthy". Probes de produção vivem nos manifests do repo
# de infra; a instrumentação (actuator/OTel) é decisão em aberto (ADR-0010).
# =============================================================================

FROM gradle:8.10-jdk21 AS builder

USER root
# O diretório de trabalho precisa ser gravável pelo usuário gradle (uid 1000),
# que o Gradle usa pra escrever .gradle/ e os outputs de build.
WORKDIR /app
RUN chown -R gradle:gradle /app

# Descritores de build primeiro, em camada própria: só invalida quando o
# script de build muda. settings.gradle.kts inclui 6 módulos, então TODOS os
# build.gradle.kts precisam existir — copiar só order+notifications (como antes)
# quebrava o `./gradlew dependencies` num `docker build` direto.
COPY --chown=gradle:gradle gradle/ gradle/
COPY --chown=gradle:gradle gradlew settings.gradle.kts build.gradle.kts ./
COPY --chown=gradle:gradle config/ config/
COPY --chown=gradle:gradle order/build.gradle.kts order/
COPY --chown=gradle:gradle notifications/build.gradle.kts notifications/
COPY --chown=gradle:gradle customers/build.gradle.kts customers/
COPY --chown=gradle:gradle pricing/build.gradle.kts pricing/
COPY --chown=gradle:gradle products/build.gradle.kts products/
COPY --chown=gradle:gradle stock/build.gradle.kts stock/

USER gradle

# Fail-fast, não "cache quente": valida que os descritores copiados resolvem
# (wrapper + plugins). A raiz do multi-projeto não tem configuration de
# dependência, então `dependencies` não baixa as libs dos módulos; e o
# /home/gradle/.gradle da imagem oficial é um VOLUME, então o que esse RUN grava
# ali não vira layer — por isso o compose monta tmpfs nesse caminho. Um COPY
# incompleto sem este RUN só quebraria dentro do `check`.
RUN ./gradlew dependencies --no-daemon
