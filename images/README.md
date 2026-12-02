# Imagens `dev` e `qa` (ADR docs/adr/0006)

Build, teste e QA rodam no llm-server, em duas imagens versionadas neste repo.
As duas são estágios do mesmo arquivo, `images/Dockerfile` (`dev` e `qa`).
A imagem de produção continua no Jib (`.woodpecker/publish.yaml`). O pipeline
que constrói e publica as duas é `.woodpecker/images.yaml` (fork
`osscontainertools/kaniko` v1.29.2, adotado pela ADR-037 do infra, sem
privileged). Não há `ARG DEV_IMAGE` nem dependência da tag `latest`: cada
estágio sai com a tag `CI_COMMIT_SHA`.

## `dev`

Toolchain: JDK 21 (Temurin), wrapper do Gradle 8.10.2 já baixado, dependências
dos 6 módulos resolvidas num `GRADLE_USER_HOME` (`/opt/gradle-home`) fora de
qualquer `VOLUME`, `git`, usuário não-root (uid 1000), sem Docker.

Contrato: no commit em que a imagem foi construída, `cd app && ./gradlew check
--offline` passa dentro dela.

## `qa`

Parte do estágio `dev` e acrescenta o cliente `psql`. O PostgreSQL **não** entra
na imagem — roda em container separado, descartável e sem volume.

### PostgreSQL (rodada em banco real)

- Imagem: `postgres:18@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328`
  (manifest multi-arch, fixada por digest; mesma major do cluster, 18).
- O container é descartável e sem volume. Como o pod sobe o Postgres ao lado é
  decisão do `devops.infra` — não há manifest de cluster aqui.

Variáveis para a rodada em banco real (o `check` continua em H2):

| Variável | Valor |
|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/order` |
| `SPRING_DATASOURCE_USERNAME` | usuário do Postgres |
| `SPRING_DATASOURCE_PASSWORD` | senha do Postgres |
| `SPRING_DATASOURCE_DRIVER_CLASS_NAME` | `org.postgresql.Driver` |
