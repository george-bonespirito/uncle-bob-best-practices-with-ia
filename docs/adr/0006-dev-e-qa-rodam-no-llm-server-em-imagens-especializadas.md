# Dev e QA rodam no llm-server, em imagens especializadas; o MacBook sai

A [ADR 0005](./0005-sessao-qa-adiada-e-roda-no-macbook.md) pôs o QA no MacBook porque ele era a única máquina com JVM, Gradle e Docker. Em 2026-12-02 o George tirou o MacBook da infraestrutura do projeto. A premissa que sustentava a 0005 deixou de existir, e com ela o único consumidor do loop `app/Dockerfile` + `app/compose.yaml` (issue #70 do tracker antigo).

O que existe hoje, segundo os reports do `devops.infra` no agent-bus:

- O OpenBot roda no k3s, no llm-server, namespace `openbot`, com JDK 21 e Gradle no pod. Um build real do uncle-bob já passou ali (ADR-036 do repo de infra, `devops.infra-000094`).
- O pod do OpenBot não alcança a rede interna do cluster: Postgres, Kafka e Apicurio do cluster estão fora de alcance (ADR-036).
- O cluster não tem Docker em lugar nenhum (ADR-011 do repo de infra). O Woodpecker roda com backend Kubernetes (ADR-026 do repo de infra).

Issue: [#3](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/3).

## Decisão

**Build, teste e verificação de QA rodam no llm-server, em duas imagens especializadas: `dev` e `qa`.** Nenhuma máquina pessoal faz parte do caminho até o merge.

**As imagens nascem neste repositório**, em `images/dev/Dockerfile` e `images/qa/Dockerfile`, e o dono é o DevOps do time (OpenBot). O Woodpecker as constrói sem daemon Docker e as publica no GHCR, ao lado da `ms-order`. Como elas rodam no llm-server (pod, recursos, Postgres ao lado) é decisão do `devops.infra`: o architect delega o quê, a infra decide o como.

**`dev`** tem:

- JDK 21 (Temurin) e o wrapper do Gradle 8.10.2 já baixado;
- as dependências dos seis módulos já resolvidas, num `GRADLE_USER_HOME` fora de qualquer `VOLUME` (a imagem oficial do Gradle declara `VOLUME /home/gradle/.gradle`, e o que um `RUN` grava ali não vira camada);
- `git`;
- usuário não-root, uid 1000;
- nenhum Docker.

Contrato: no commit em que a imagem foi construída, `cd app && ./gradlew check --offline` passa dentro dela.

**`qa`** parte da `dev` e acrescenta o cliente `psql`. O PostgreSQL roda num container separado, descartável e sem volume, na mesma major do cluster (18), com versão fixada. Ele nunca entra na imagem `qa`. O `check` continua em H2. A rodada contra PostgreSQL troca o datasource por variáveis de ambiente, como o QA já fez em `qa-000013` e `qa-000014`. A `qa` não constrói imagens de container.

**`app/Dockerfile`, `app/compose.yaml` e `app/.dockerignore` são removidos.** A imagem de produção continua sendo a do Jib (`.woodpecker/publish.yaml`).

**Evidência de "passou"** é saída produzida dentro dessas imagens: SHA, comando e saída. Saída de outro ambiente não libera tarefa. Até as imagens serem publicadas, vale a saída do pod do OpenBot no llm-server, identificada como tal no relatório.

## Por que

**A premissa da 0005 caiu.** O MacBook era a única máquina com a stack. Sem ele, ou o build roda no llm-server ou não roda em lugar nenhum.

**Imagem versionada em vez do ambiente que o pod tiver.** O pod do OpenBot já compila, mas o que ele tem instalado é estado da plataforma, não do projeto. Uma imagem no repositório fixa a toolchain no mesmo commit que o código. Dev, QA e, se o DevOps quiser, o `check` do Woodpecker passam a rodar sobre a mesma coisa, e "passou na minha máquina" deixa de ter sentido.

**PostgreSQL descartável no QA.** O H2 esconde diferenças que importam aqui. A revisão de 2026-10-04 da ADR order/0004 mediu nos dois bancos o `CHECK` e o `UNIQUE` da V5. E o QA aprovou o import transacional rodando contra PostgreSQL 18 (`qa-000013`). O banco do cluster está fora de alcance do pod (ADR-036), então o banco vem junto, descartável.

**Remover o compose em vez de mantê-lo.** O único consumidor era o MacBook, e o compose supõe um daemon Docker que não existe no llm-server nem no cluster. Mantê-lo seria uma segunda definição da toolchain, sem ninguém que a rode, o mesmo defeito do estágio `runtime` órfão que o PR #1 removeu.

## O que isso custa

- Duas imagens a manter. Elas precisam ser reconstruídas quando `app/gradle/libs.versions.toml`, `app/settings.gradle.kts` ou algum `build.gradle.kts` mudar; senão o `--offline` quebra e o build volta a baixar tudo.
- Construir imagem sem Docker depende do que o runner do Woodpecker permite (Kaniko ou equivalente). Isso é do `devops.infra`.
- Ninguém roda `docker build` para conferir um Dockerfile antes do CI. Só o pipeline prova a imagem.
- O loop "teste local contra os brokers reais do cluster" da [ADR de app 0006](../../app/docs/adr/0006-dev-loop-and-deployment-topology.md) fica sem executor: o pod não alcança Kafka nem Apicurio do cluster. Teste de integração com Kafka continua sem lugar. Já era bloqueado pelo worker-polling inexistente (PRD, seção 7, item 10); agora também por rede.

## Alternativas rejeitadas

**Usar o JDK que o pod do OpenBot já tem, sem imagem própria.** É o estado de hoje e funciona, mas a toolchain fica fora do repositório: muda quando a plataforma muda, sem commit que registre.

**O estágio `builder` do `app/Dockerfile` vira a imagem `dev`.** Reaproveita o PR #1, mas mistura o Docker context do app com o da toolchain e herda o problema do `VOLUME`. A decisão foi remover o loop inteiro.

**QA também constrói imagens de container (BuildKit rootless).** Pede mais privilégio no pod e não tem consumidor: o Jib constrói a imagem de produção sem daemon.

**QA só com H2.** Mais simples, mas deixa passar exatamente a classe de erro que já apareceu: constraint e comportamento de concorrência diferentes entre H2 e PostgreSQL.

## Consequências

- **ADR 0005:** a regra "QA roda no MacBook" fica superada por esta ADR; nota anexada lá. O que vale da 0005 sobre o canal `qa.ndjson` continua.
- **ADR 0004:** worktree isolado por sessão não muda. A menção ao MacBook no "Mecanismo" vira histórico.
- **ADR de app 0006:** nota anexada. O loop container-first via compose sai; a parte de deploy por ArgoCD não muda.
- **PR #1** (Dockerfile do loop local) é fechado sem merge. **PR #2** (gate `check` no Woodpecker) segue; quando a `dev` existir, o step `check` pode usá-la como imagem.
- **Docs que citam o MacBook** (`AGENTS.md`, `README.md`, `docs/agents/multi-session.md`, ADR 0002, skills `infra-relay` e `using-git-worktrees`) são atualizados depois do aceite desta ADR. Os comandos de `AGENTS.md`/`README.md` mudam no mesmo PR que remove o compose.
- **agent-bus:** o papel `dev.uncle-bob` estava amarrado ao MacBook. Mudar os papéis é PR em `bus/roles/` do agent-bus, à parte.
- **Bloqueios de publicação**, pedidos ao `devops.infra` em `architect-000188`: o Woodpecker não reporta status nos PRs do GitHub, e o dono do pacote no GHCR diverge entre o Jib (`george-bonespirito`) e o secret (`torgge`).

Status: accepted

## Revisão (2026-12-02): o PostgreSQL do QA vem embutido no teste, não num container ao lado

Esta ADR foi aceita com o merge do [PR #4](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/pull/4) em 2026-12-02. Por isso o `Status` acima passou de `proposed` para `accepted`.

**O que muda.** O corpo diz que o PostgreSQL da rodada em banco real "roda num container separado, descartável e sem volume", e que o Postgres ao lado do pod é decisão do `devops.infra`. O George decidiu outra coisa no canal lab.bonespirito.com (grill de 2026-12-02, pergunta 1, opção A):

- O PostgreSQL 18 vem como **dependência de teste**: binários do `embedded-postgres` (zonky), versão fixada em **18.7**.
- O próprio teste sobe um banco descartável numa porta livre e o derruba no fim.
- Isso roda numa task Gradle própria, **`integrationTest`**, fora do `check`.

Com isso, a rodada em PostgreSQL roda igual no pod do OpenBot, nas imagens `dev` e `qa` e num step do Woodpecker, sem Docker e sem container ao lado.

**Por que.**

- O pod do OpenBot e o cluster não têm Docker (ADR-011 e ADR-036 do repo de infra). O container ao lado dependia do `architect-000189`, aberto e sem prazo.
- Testado em 2026-12-02 no pod do OpenBot: o PostgreSQL 18.7 desses binários sobe como uid 1000, sem Docker. `initdb`, start, conexão na porta e stop saíram com exit 0.
- O mesmo comando roda no CI. A rodada em banco real deixa de ser um ritual que só o QA executa.

**O que continua.**

- O `check` segue em H2.
- Nenhum PostgreSQL roda como serviço da imagem `qa`. Os binários são dependência de teste do Gradle, resolvida no cache da `dev` como as demais.
- A execução de Dev e QA dentro das imagens continua com o `devops.infra` (`architect-000189`), agora sem Postgres ao lado.

**O que custa.**

- Os binários são um build da zonky, não a imagem oficial do PostgreSQL, e somam cerca de 15 MB ao cache de dependências.
- A versão fica fixada em 18.7. A minor do cluster não foi confirmada: confirmar e alinhar quando der.
- O diretório de dados do `initdb` precisa ser gravável onde o teste roda, inclusive no step do Woodpecker.
- A `integrationTest` não faz parte do gate `check`. Rodá-la no Woodpecker é decisão à parte.

**Alternativas rejeitadas.**

- **Container ao lado do pod, montado pelo `devops.infra`** (o texto original): depende da infra, sem prazo, e o CI não repete a rodada.
- **O QA sobe os binários à mão e aponta o datasource para eles:** não muda código, mas é manual e o CI não repete.

**Consequências.**

- `images/README.md`: a seção "PostgreSQL (rodada em banco real)", com a imagem `postgres:18@sha256:…` e as variáveis `SPRING_DATASOURCE_*`, fica obsoleta quando a `integrationTest` entrar. Atualizar no mesmo PR da task ou logo depois.
- O `devops.infra` é avisado no agent-bus, pela outbox do `devops.app`, de que a ADR dele cobre só a execução de Dev e QA nas imagens.

## Revisão (2026-12-02): as duas imagens são estágios de um Dockerfile só

**O que muda.** O corpo diz que as imagens nascem em `images/dev/Dockerfile` e `images/qa/Dockerfile`. Desde o [PR #7](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/pull/7), elas são estágios de um arquivo só, `images/Dockerfile`:

- `cache` roda o `check` e baixa as dependências do Pitest num `GRADLE_USER_HOME` (`/opt/gradle-home`);
- `dev` copia só esse `GRADLE_USER_HOME`, sem o código-fonte;
- `qa` parte da `dev` e acrescenta o `psql`.

O pipeline é `.woodpecker/images.yaml`, com BuildKit rootless (ADR-037 do repo de infra), sem `privileged`. No PR, ele constrói o alvo `qa` sem publicar. Na main, publica `uncle-bob-dev` e `uncle-bob-qa` no GHCR com a tag do SHA, e o `prove-contract` roda o contrato desta ADR dentro da `dev`.

**Por que.** Um arquivo com estágios faz o `check` do estágio `cache` rodar uma vez só para as duas imagens, e a `qa` herda da `dev` sem depender de uma `dev` já publicada.

**O que não muda.** O conteúdo de cada imagem, o contrato da `dev` e a regra de evidência. Enquanto as imagens não estiverem publicadas, a evidência continua sendo a saída do pod do OpenBot, identificada como tal.

## Revisão (2026-12-03): a evidência antes do merge e o que é "pronto"

Decisão do George no canal `lab.bonespirito.com`, em 2026-12-03 (opção A).

**O que muda.**

- **Evidência antes do merge.** O corpo diz que, depois de publicadas as imagens, só vale a saída de dentro delas. As imagens foram publicadas em 2026-12-03 (pipeline #53 do Woodpecker, main `6e6f475`), mas Dev e QA ainda não têm onde rodar dentro delas: essa execução é do `devops.infra` (`architect-000189`). Até ela existir, antes do merge vale a saída do pod do OpenBot no llm-server, identificada como tal, **mais** o CI verde. O Woodpecker já roda o `check` dentro do build da imagem. Quando a execução nas imagens for entregue, volta a valer a regra do corpo.
- **"Pronto".** O merge deixa de ser o fim da tarefa. Uma tarefa só está **concluída** quando a imagem do serviço está implantada no ambiente e verificada, com Dev e QA acompanhando. O merge não espera o deploy, e o fechamento da issue espera. Os estados e quem move cada um ficam em [`docs/agents/multi-session.md`](../agents/multi-session.md), seção "Ciclo de uma tarefa".

**Por que.**

- A regra estrita deixaria Dev e QA sem como liberar tarefa até a entrega do `devops.infra`, e a esteira pararia.
- A prova de que a aplicação funciona é o deploy verificado, não o teste antes do merge. A evidência antes do merge vira um gate, não a conclusão.

**O que custa.**

- Até a execução nas imagens, a evidência de Dev e QA fica fora da toolchain versionada. Quem a amarra ao commit é o CI verde.
- O deploy do `ms-order` ainda não fecha sozinho:
  - o bump do digest em `bases/ms-order` (repo de infra) é manual;
  - do pod do OpenBot, Dev e QA não leem o ArgoCD nem alcançam o serviço;
  - o `ms-order` está em `replicas: 0`, por decisão do George.
- O George aprovou em 2026-12-03 o pedido ao `devops.infra`: bump automático, leitura do ArgoCD e verificação pós-deploy. Até a entrega, tarefas do `ms-order` param em "publicada", com a issue aberta.

**Alternativas rejeitadas.**

- **Só a saída de dentro das imagens (B):** para Dev e QA sem ganho, porque a prova forte agora vem depois do deploy.
- **Só a saída do CI (C):** o CI roda o `check`, mas não a `integrationTest` nem a verificação do QA.

## Revisão (2026-12-03): a evidência antes do merge é o log do CI do PR, rodado dentro das imagens

Decisão do George no canal `lab.bonespirito.com`, em 2026-12-03: resolver sem depender do `devops.infra`. Quem entregou foi o [PR #15](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/pull/15), e a prova é o pipeline #65 do Woodpecker. Esta revisão encerra a regra provisória da revisão anterior e resolve a [issue #14](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/14).

**O que muda.**

- **A evidência antes do merge é o log do Woodpecker no PR** (`.woodpecker/check.yaml`):
  - o step `check` roda `./gradlew check` na imagem `uncle-bob-dev`;
  - o step `integration-test` roda `:order:integrationTest` na imagem `uncle-bob-qa`, com o PostgreSQL 18.7 embutido;
  - cada step imprime onde rodou (uid, sistema, imagem com digest) e os totais de testes. A última linha é `RESULTADO: OK` ou `RESULTADO: FALHA`.
- **A saída do pod do OpenBot deixa de valer como evidência.** Dev e QA podem usar o pod para trabalhar, mas não para liberar o merge.
- **A regra provisória da revisão anterior acabou** (a saída do pod mais o CI verde). O pedido ao `devops.infra` de execução nas imagens (`architect-000189`) deixa de ser necessário para isso.
- **O resto da revisão anterior continua valendo.** "Pronto" é a imagem implantada e verificada. Os estados ficam em [`docs/agents/multi-session.md`](../agents/multi-session.md), seção "Ciclo de uma tarefa".

**Por que.**

- O Woodpecker já roda num pod do cluster, sem Docker e sem `privileged`. Para rodar dentro das imagens do projeto, bastou trocar a imagem dos steps. Não precisou de nada novo da infra.
- O log do Woodpecker tem três vantagens sobre a saída do pod:
  - fica preso ao SHA do PR;
  - sai da toolchain versionada;
  - qualquer um lê pela API, sem token.

  A saída do pod depende do ambiente da plataforma e de quem a copia para o relatório.

**O que custa.**

- Para ter prova, Dev e QA precisam fazer push no PR. Cada rodada ocupa a fila do Woodpecker, que roda um workflow por vez.
- As imagens do `check.yaml` estão fixadas pelo digest da main `6e6f475`. A troca para a tag móvel `main` é um PR seguinte, que precisa de `pull: true`.
- O cache de dependências da imagem vem do último push da main que mudou a toolchain. Um PR que muda dependência baixa o que falta, e o log diz quantos downloads houve.
- O próprio PR pode mudar o script que imprime a prova (`.woodpecker/scripts/gradle-in-image.sh`). Quem revisa o PR precisa olhar esse arquivo.

**Alternativas rejeitadas.**

- **Esperar o `devops.infra` entregar a execução nas imagens:** não tinha prazo, e o George decidiu não depender dela.
- **Manter a saída do pod mais o CI verde:** deixa a prova fora da toolchain versionada.

---

## Nota (2026-12-05): o Kafka embutido e a premissa do worker-polling

"O que isso custa" diz que teste de integração com Kafka continua sem lugar e que já era bloqueado pelo worker-polling inexistente. As duas coisas mudaram:

- **Kafka:** passa a rodar embutido na JVM do teste. Ver a nota de 2026-12-05 da [ADR de app 0006](../../app/docs/adr/0006-dev-loop-and-deployment-topology.md).
- **Worker-polling:** a premissa estava errada. O worker-polling mora nos MS de dado, e o MS Order só consome os tópicos de resultado. O PRD, seção 7, item 10, foi corrigido junto com a [ADR order/0021](../../app/order/docs/adr/0021-applying-data-enrichment-results.md).

O que esta ADR decide não muda.
