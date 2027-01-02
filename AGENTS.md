# AGENTS.md — uncle-bob-best-practices-with-ia

Repositório do domínio Order Processing (supply chain reference) + pipeline de transcrição Uncle Bob. Código ganha de doc; se conflitar, `git log` responde.

## Estado

Domínio em `app/`: design completo, implementação iniciada (vertical slice Bulk Import em `:order`). O que existe: Gradle multi-projeto (Kotlin DSL), Spring Boot 3.3, Flyway, 11 `.feature` Gherkin (10 `@pending`), imagens `dev`/`qa` em `images/` (ADR `docs/adr/0006`), task `:order:integrationTest` em PostgreSQL 18.7 embutido. O que **não** existe: cliente Kafka, worker-polling/Conductor, porta configurada (default 8080), testes de integração Saga. Rastreador vivo: [`app/docs/specs/order-processing-prd.md` seção 7](app/docs/specs/order-processing-prd.md) ("Partes cinzentas").

Transcrição em `doc/transcripts/`: `build.mjs` limpa `transcript-1.txt` → `uncle-bob-software-fundamentals-ai.md`. Idempotente, sem dependências.

## Territórios

Dois sem relação: `app/` (domínio) e `doc/transcripts/` (pipeline ASR). Skills em `app/` tratam `app/` como raiz.

## O domínio Order Processing

9 bounded contexts em `app/`: **Order**, **Customers**, **Products**, **Pricing**, **Stock**, **Contabil**, **Invoice**, **Route**, **Notifications**. Entrada: [`app/GLOSSARY-MAP.md`](app/GLOSSARY-MAP.md) (relações) → cada contexto tem `GLOSSARY.md` (linguagem ubíqua) + `docs/adr/` (decisões locais) + `src/test/resources/features/` (Gherkin). ADRs de sistema em [`app/docs/adr/`](app/docs/adr/). Diagramas C4 editáveis em [`app/docs/diagrams/`](app/docs/diagrams/).

Implementado hoje: `:order` (Bulk Import: `ImportOrdersController`, parser CSV, policies, Flyway V1–V5, Actuator só com `/actuator/health`) e `:notifications` (main só tem `NotificationsApplication.kt`). 10 de 11 `.feature` em `@pending` — só `bulk_import` está fora.

## Comandos

```bash
# Transcrição
node doc/transcripts/build.mjs

# Domínio (roda na imagem dev, no llm-server — ADR docs/adr/0006)
cd app && ./gradlew check --no-daemon

# Um teste só:
cd app && ./gradlew :order:test --tests "com.bonespirito.order.domain.policy.ParsedRowTest"

# Rodada em banco real (PostgreSQL 18.7 embutido, fora do check):
cd app && ./gradlew :order:integrationTest --no-daemon
```

Não há `./gradlew` na raiz; build é `cd app && ./gradlew check --no-daemon`. Testes rodam em H2 in-memory (`app/*/src/test/resources/application.yml`) — `check` não precisa do cluster k3s. A `integrationTest` sobe e derruba o próprio PostgreSQL (revisão de 2026-12-02 da ADR `docs/adr/0006`), sem Docker.

## Convenções que o modelo não deriva

- **ADR**: numerada por escopo (`app/docs/adr/`, `app/<ctx>/docs/adr/`). Revertida não apaga — nota datada no fim. Revisão **anexa**, não reescreve. Skill: `.agents/skills/adr-new/`.
- **Diagrama**: `.drawio.svg` no mesmo PR da decisão. Hook avisa o que ficou para trás.
- **Infra**: cluster em repo separado (`bonespirito-cluster-k3s-infra`). Coordenação via [`agent-bus`](https://github.com/george-bonespirito/agent-bus) (outbox NDJSON por papel). Skill: `.agents/skills/infra-relay/`.
- **Enforcement de contexto de vendor** (ADR-005 do agent-bus): nenhum `CLAUDE.md`/`CLAUDE.local.md` no repo, nenhuma referência viva a `CLAUDE.md` fora de `.vendor-context-allow`. Duas camadas, uma implementação (`scripts/check-vendor-context.sh`, fonte canônica no agent-bus): hook local (`scripts/hooks/pre-commit`, `--staged`) + CI (`.woodpecker/vendor-context.yaml`, `--all`). Instalar o hook **uma vez por clone**: `git config core.hooksPath scripts/hooks` — não vem com o commit.
- **Build/teste**: no llm-server, nas imagens `dev`/`qa` (ADR `docs/adr/0006`). Nenhuma máquina pessoal entra no caminho até o merge. Evidência de "passa" é SHA, comando, saída e onde rodou. Alegação de "funciona" sem evidência não é verificada.
- **Ciclo da tarefa**: estados, quem move cada um, evidência antes do merge e quando a tarefa conclui (imagem implantada e verificada). PR referencia a issue com `Refs #N`. Fonte: [`docs/agents/multi-session.md`](docs/agents/multi-session.md), "Ciclo de uma tarefa".
- **Tracker**: GitHub Issues (público, leitura anônima). `gh` CLI. Labels mattpocock. Skill: `.agents/skills/issue-ops/`.
- **Quality gate**: `detekt` + testes + JaCoCo (LINE≥80% BRANCH≥70%) + ArchUnit + Pitest (domain.policy.*, 80%). Pitest fica **fora** do `check` (caro, de propósito) — rode `./gradlew pitest` à parte. Skill: `.agents/skills/quality-gate/`.
- **Gherkin**: `cucumber.filter.tags=not @pending` — remover a tag `@pending` do cenário é o gesto que o põe no check. Implementação de um cenário começa aí.

## Jornadas e E2E

Catálogo e regras: [`app/docs/jornadas.md`](app/docs/jornadas.md). Antes de criar teste de integração ou E2E, ache a jornada ali e atualize o teste que ela já tem.

- Teste que fica precisa de **prova de vermelho** no PR: o que foi quebrado e a mensagem da asserção que falhou.
- Regressão de bug vai na camada mais baixa que o reproduz.
- Ao reparar teste, não troque o valor esperado nem desligue o teste sem o OK do George. Backlog é `@pending` no Gherkin; `@Disabled` e `Assumptions` reprovam o step `jornadas`.

## Fronteiras

- Esta sessão (`dev.uncle-bob`, `DEVELOPER` Manager, no llm-server) implementa, compila, testa, abre PR no domínio.
- Não escreve no repo de infra (`bonespirito-cluster-k3s-infra`) — `devops.infra` decide o como.
- Não mergeia PR. Quem mergeia está em [`docs/agents/multi-session.md`](docs/agents/multi-session.md), "Trabalho paralelo". PR nasce `WIP:`.
- Branch: `<tipo>/<role>/<slug>` (ex.: `feature/developer/bulk-import`).
- Commit: Conventional Commits + emoji.

## Ponteiros

- Política de time (identidade, autoridade, trabalho paralelo, ciclo da tarefa): [`docs/agents/multi-session.md`](docs/agents/multi-session.md)
- Tracker e triagem: [`docs/agents/issue-tracker.md`](docs/agents/issue-tracker.md)
- Domain docs: [`app/GLOSSARY-MAP.md`](app/GLOSSARY-MAP.md), [`app/docs/adr/`](app/docs/adr/), [`app/<ctx>/GLOSSARY.md`](app/order/GLOSSARY.md)
- Skills: `.agents/skills/` (fonte) + symlink `.claude/skills/`

## Vendor

`.claude/` guarda **só** hooks (`.claude/hooks/`), subagents (`.claude/agents/`), `settings.json` — vendor irredutível (Cursor importa hooks lendo `.claude/settings.json`). Skills movidas para `.agents/skills/` com symlink em `.claude/skills/`. `doc/transcripts/CLAUDE.md` virou `doc/transcripts/README.md` (documentação comum, referenciada pela raiz).
