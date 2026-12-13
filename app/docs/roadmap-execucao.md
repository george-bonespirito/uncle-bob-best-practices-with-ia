# Roadmap uncle-bob: o que está feito e o que falta

Estado na main `cff7f3e` (2026-12-13). Os dias de esforço são estimativa do CTO, não medida.
O roadmap antigo (fases de grilling, só desenho) está em `app/docs/diagrams/project-roadmap.drawio.svg`. Este documento o substitui na parte de execução.

```mermaid
flowchart LR
  classDef done fill:#c8e6c9,stroke:#2e7d32
  classDef todo fill:#eeeeee,stroke:#757575
  classDef infra fill:#ffcdd2,stroke:#c62828

  F0["Base<br/>9 contextos, ADRs, CI Woodpecker,<br/>imagens dev/qa, Bulk Import"]:::done
  F1["Fatia 1<br/>health + V5 (reenvio após FAILED)"]:::done
  DE1["DE-1 ADR 0021"]:::done
  DE2["DE-2 V6 + regra pura"]:::done
  DE3["DE-3 ApplyProcessingResult + V7"]:::done
  DE4["DE-4 fila SKIP LOCKED + V8<br/>critério de concorrência"]:::done
  DE5["DE-5 consumer Kafka → fila + DLT<br/>(PR #46)"]:::done
  DE6["DE-6 workers Conductor<br/>(Customers, Products, Pricing)"]:::infra
  DE7["DE-7 sub-workflow + e2e no cluster<br/>+ envelope do DLT no Apicurio"]:::infra
  F3["Fatia 3 (#20–#22, #25)<br/>Contabil, Invoice, Route, Stock parcial<br/>regras puras"]:::todo
  F2["Fatia 2<br/>Saga do Order (status, compensação, #23)"]:::todo
  F4["Fatia 4<br/>persistência dos outros MS"]:::todo
  F5["Fatia 5<br/>Kafka/Conductor reais, métricas, OTel"]:::infra
  F6["Fatia 6<br/>orquestração: Invoice, Hold Conversion,<br/>liberação de estoque, Notifications/CDC"]:::infra
  OPS["ms-order implantado e verificado<br/>(hoje replicas 0)"]:::infra

  F0 --> F1 --> DE1 --> DE2 --> DE3 --> DE4 --> DE5 --> DE6 --> DE7
  DE4 --> F3 --> F4
  DE5 --> F2
  F4 --> F5 --> F6
  DE7 --> F6
  F6 --> OPS
```

Legenda: verde = na main; cinza = não começou; vermelho = depende do cluster (Conductor, Debezium, Apicurio) ou de ligar o `ms-order`.

## Feito (na main)
- Contextos e linguagem dos 9 MS; ADRs; PRD; CI no Woodpecker; imagens dev/qa públicas; contract test do Avro.
- Esteira da main verde de ponta a ponta (build, provas, promoção das tags, `verify-deploy`): pipelines #126, #131 e #137.
- Bulk Import completo, health `/actuator/health`, V5.
- Data Enrichment, lado do MS Order: ADR 0021, V6 (snapshots), V7 (idempotência por `resultId`), V8 (fila `order_update_event`, SKIP LOCKED, `version` forçado), DE-5 (consumer Kafka dos 3 tópicos de resultado, classificador ADR 0007, envelope do DLT ADR 0020). Critério de concorrência provado em PostgreSQL 18.7.
- Testes: 343 no `check`, 203 no `integration-test`.

## Falta
1. Fatia 3 (#20 esqueleto, #21 Contabil, #24 Invoice, #25 Route, #22 Stock parcial): regras puras, sem cluster. ~5–8 dias.
2. Fatia 2: Saga do Order (cenários `@pending`, #23 corrige a spec da Invoice). ~4–6 dias.
3. Fatia 4: persistência dos outros MS. ~3–6 dias.
4. DE-6 e DE-7: dependem de Conductor/Debezium no cluster. Não existe conector nem tópico para `order_update_event`; o Architect desenha o caminho. A #34 ganha item de aceite para o envelope do DLT no Apicurio.
5. Fatias 5 e 6: Kafka e Conductor reais, métricas, orquestração e CDC/Notifications. ~14–25 dias.
6. Antes de ligar o `ms-order`: log de erro no pool, `ORDER_KAFKA_BOOTSTRAP` e `ORDER_KAFKA_REGISTRY_URL` no manifesto, cache de schema.
7. Limpeza: `Thread.sleep` no `ConcurrentDuplicateUploadTest`, issue #44 (linha CLAIMED presa), comentário do `images.yaml` que cita commit inexistente.
8. Decisão aberta: issue #37 (ADR order/0014–0015 contra a raiz 0008), antes da Stock Validation.

Calendário estimado até o objetivo: 4 a 7 semanas.

## Hoje não está pronto de ponta a ponta
Nenhuma fatia está "implantada e verificada" com tráfego real: `ms-order` está em replicas 0 e o consumer Kafka só foi provado em testes (Kafka embutido, PostgreSQL 18.7), não contra Kafka e Apicurio reais.
