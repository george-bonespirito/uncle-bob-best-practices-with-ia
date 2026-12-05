# Dev/test loop mira o cluster real; deploy de produção via ArgoCD; WhatsApp sem exposição pública

Três decisões relacionadas ao ambiente on-premise (K3s + ArgoCD, `bonespirito-cluster-k3s-infra`), fechando o que faltava do item "Direção K3s".

**Dev/test loop:** o código do MS Order roda em container local (`docker compose run --rm app ./gradlew check`, container-first mantido), mas conecta nos brokers **reais do cluster** (Postgres, Kafka, Apicurio via NodePort) em vez de duplicar Postgres/Kafka/Apicurio localmente. Motivo: já era a direção decidida antes mesmo do cluster existir de verdade ("brokers provisionados direto no K3s desde o início, evita setup descartável") — confirmado agora que o cluster é real. Sem ambiente "funciona local, quebra no cluster" por divergência de versão/config dos brokers.

**Deploy de produção:** MS Order (e, à medida que forem implementados, os outros 8 MS) roda **de verdade no cluster**, como Application do ArgoCD, mesmo padrão App of Apps já usado pros brokers (`bonespirito-cluster-k3s-infra/apps/<serviço>-app.yaml`). Isso é distinto do dev/test loop acima — teste roda local conectando ao cluster; a aplicação em si, quando "implantada", roda dentro do cluster.

**Consequência não resolvida, nova:** ArgoCD referencia uma imagem de container — não existe ainda definição de onde a imagem Docker do MS Order é construída e publicada (registry). Isso não é o mesmo problema que "deploy mechanism" (já resolvido — é GitOps/App of Apps) — é especificamente about build+publish da imagem antes do ArgoCD conseguir referenciá-la. Fica como novo item em aberto (ver PRD, partes cinzentas).

**WhatsApp:** MS Notifications só **envia** mensagem (chamada de saída pra API do provedor) — não recebe webhook de confirmação/opt-out no escopo atual. Resolve a exposição de rede sozinho: NodePort/LAN já basta, servidor só precisa de saída pra internet. Nenhuma exposição pública, túnel ou port forwarding necessário.

Status: accepted

## Revisão (2026-12-02): o loop via compose sai

O MacBook, única máquina que rodava `docker compose run --rm app ./gradlew check`,
saiu da infraestrutura do projeto. A
[ADR `docs/adr/0006`](../../../docs/adr/0006-dev-e-qa-rodam-no-llm-server-em-imagens-especializadas.md) (de time, não esta)
remove `app/Dockerfile`, `app/compose.yaml` e `app/.dockerignore`. Dev e QA passam
a rodar `./gradlew check` no llm-server, em imagens `dev` e `qa` versionadas no
repositório. Issue: [#3](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/3).

O que muda nesta ADR: o **dev/test loop contra os brokers reais do cluster** fica
sem executor. O pod do OpenBot não alcança a rede interna do cluster (ADR-036 do
repo de infra). Por isso o QA testa contra PostgreSQL descartável, e teste de
integração com Kafka e Apicurio continua sem lugar.

O que não muda: deploy de produção pelo ArgoCD, imagem publicada pelo Jib, e
WhatsApp sem exposição pública.

## Nota (2026-12-05): o Kafka passa a ter lugar dentro da JVM do teste

A revisão acima diz que teste de integração com Kafka e Apicurio continua sem lugar. Para o Kafka, isso muda. O consumer da Data Enrichment (DE-5, [issue #31](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/31)) é testado com o broker embutido do `spring-kafka-test`. Ele roda dentro da JVM do teste, sem Docker e sem a rede do cluster. Esta nota é o registro da decisão; ela vem da opção A da [issue #26](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/26), escolhida pelo CTO em 2026-12-05.

O que continua sem lugar local:

- **Apicurio:** nos testes, o registry é simulado.
- **Conductor.**
- **Os brokers reais do cluster.** A prova contra eles vem no ponta a ponta do DE-7 ([issue #34](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/34)), rodado no cluster.
