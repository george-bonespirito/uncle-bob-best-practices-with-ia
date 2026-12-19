# Imagens `dev` e `qa` (ADR docs/adr/0006)

Build, teste e QA rodam no llm-server, em duas imagens versionadas neste repo.
As duas são estágios do mesmo arquivo, `images/Dockerfile` (`dev` e `qa`).
A imagem de produção continua no Jib (`.woodpecker/publish.yaml`). O pipeline
que constrói e publica as duas é `.woodpecker/images.yaml` (BuildKit
rootless, ADR-037 do infra, sem privileged). Não há `ARG DEV_IMAGE` nem
dependência da tag `latest`: cada
estágio sai com a tag `CI_COMMIT_SHA`.

## `dev`

Toolchain: JDK 21 (Temurin), wrapper do Gradle 8.10.2 já baixado, dependências
dos 6 módulos resolvidas num `GRADLE_USER_HOME` (`/opt/gradle-home`) fora de
qualquer `VOLUME`, `git`, usuário não-root (uid 1000), sem Docker.

Contrato: no commit em que a imagem foi construída, dentro dela passam
`cd app && ./gradlew check --offline` e `cd app && ./gradlew :order:kafkaTest :customers:kafkaTest
--offline`.

## `qa`

Parte do estágio `dev` e acrescenta o cliente `psql`. Nenhum PostgreSQL roda como
serviço da imagem, e não há container ao lado.

### PostgreSQL (rodada em banco real)

A rodada em banco real é a task `:order:integrationTest`, fora do `check`
(revisão de 2026-12-02 da ADR [`docs/adr/0006`](../docs/adr/0006-dev-e-qa-rodam-no-llm-server-em-imagens-especializadas.md)):

```bash
cd app && ./gradlew :order:integrationTest --no-daemon
```

- O próprio teste sobe um PostgreSQL 18.7 embutido (binários do
  `embedded-postgres` da zonky, dependência de teste do Gradle) numa porta livre e
  o derruba no fim. Sem Docker.
- A versão fica fixada em 18.7 em `app/gradle/libs.versions.toml`, até a minor do
  cluster ser confirmada.
- Binários e dados ficam em `app/order/build/embedded-pg`. Para mudar o lugar:
  variável `EMBEDDED_POSTGRES_DIR` ou `-Pembedded.postgres.dir`. O diretório
  precisa ser gravável pelo uid 1000.
- O `check` continua em H2 e não roda essa task.
