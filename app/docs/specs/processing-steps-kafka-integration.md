# Integration: MS de dado (Customers/Products/Pricing/Contabil/Stock/Route/Invoice) ↔ MS Order (via Kafka)

**Status:** Draft
**Author:** george@bonespirito.com (via Claude Code, sessão de grilling)
**Date:** 2026-08-27

## Purpose

Cada um dos 7 MS de dado, ao concluir sua task no workflow do Orkes (via worker-polling, ADR raiz 0001), publica o resultado num tópico Kafka dedicado. MS Order consome, grava em staging e aplica ao Order (ADR order/0003), e o Orkes usa o resultado (sucesso/falha) para decidir avanço ou compensação do workflow (ADR raiz 0002).

## Contract

- **Protocol:** Kafka, Avro + Apicurio Registry (ADR raiz 0003)
- **Direction:** MS de dado → MS Order, unidirecional. MS Order nunca publica nesses tópicos.
- **Topics** (um por task do Conductor — ADR raiz 0004; Data Enrichment é sub-workflow de 3 tasks, ADR raiz 0001):

| Tópico | Producer | Payload (Avro, além do envelope comum) |
|---|---|---|
| `order.customer-enrichment.result` | MS Customers | `customerSnapshot` (`name` legal, `document`, endereço de entrega padrão) — sem contato: WhatsApp Phone é consultado em runtime, ver [`customers-api-contract.md`](./customers-api-contract.md) |
| `order.product-enrichment.result` | MS Products | `productSnapshots[]` (sku, name, categoria e Product Status por item do pedido) |
| `order.pricing.result` | MS Pricing | `unitPrices[]` (sku, valor unitário, moeda) |
| `order.credit-validation.result` | MS Contabil | `creditStatus` (APPROVED/REJECTED), `creditHoldId` (nullable, presente só se APPROVED) |
| `order.stock-validation.result` | MS Stock | `stockReservationId` (nullable, presente só se sucesso), `reservedItems[]` |
| `order.route-calculation.result` | MS Route | `routeId`, `trackingCode`, `estimatedDelivery` |
| `order.invoice-generation.result` | MS Invoice | `invoiceNumber`, `invoiceIssuedAt` |

- **Envelope comum** (todo tópico acima, além do `payload` específico da linha):

| Campo | Tipo | Descrição |
|---|---|---|
| `orderId` | string (UUID) | correlação com o Order |
| `resultId` | string (UUID) | identificador do resultado, **determinístico**: derivado do `workflowTaskId` e do `attempt`, para que a mesma tentativa publicada duas vezes tenha o mesmo `resultId` — chave de idempotência na aplicação ao Order ([ADR order/0021](../../order/docs/adr/0021-applying-data-enrichment-results.md)) |
| `workflowTaskId` | string | ID da task instance no Conductor — rastreabilidade |
| `attempt` | int | número da tentativa (1-based) que produziu este resultado |
| `outcome` | enum: `SUCCESS`, `FAILURE` | |
| `occurredAt` | long (epoch millis) | quando o MS terminou de processar |
| `failureReason` | string, nullable | populado só se `outcome=FAILURE`. Cadastro ausente na Data Enrichment usa código fixo: `CUSTOMER_NOT_FOUND`, `PRODUCT_NOT_FOUND` ou `PRICE_NOT_FOUND` ([ADR order/0021](../../order/docs/adr/0021-applying-data-enrichment-results.md)) |
| `payload` | record | específico por tópico, null se `outcome=FAILURE` |

## Sequence diagram

Ver diagrama de sequência do fluxo compensatório em `app/docs/specs/order-processing-prd.md` (seção 4) — mesmo mecanismo, este documento detalha o contrato de mensagem que ali é só "publica resultado".

## Resilience

- **Timeout/retry do worker-polling (task do Conductor):** 3 tentativas, backoff exponencial (1s / 5s / 15s). Esgotadas as tentativas, a task é marcada como falha permanente — dispara compensação se a Processing Step for hard-blocking (ADR raiz 0002).
- **Cadastro ausente na Data Enrichment não passa pelo retry e não compensa:** o worker publica o `FAILURE` com o código fixo e reporta a task como erro terminal, e o Order espera em `AWAITING_MASTER_DATA` ([ADR order/0011](../../order/docs/adr/0011-async-only-enrichment-await-master-data.md) e [ADR order/0022](../../order/docs/adr/0022-no-item-fulfilled-rule-and-enrichment-gate.md), seção 3).
- **Data Enrichment: publicar antes de reportar, e o portão.**
  - Os 3 workers publicam no Kafka antes de reportar a task ao Conductor, em todo desfecho.
  - O workflow só passa da Data Enrichment depois que o MS Order completa o portão `enrichment-applied`, com o resultado já aplicado ([ADR order/0022](../../order/docs/adr/0022-no-item-fulfilled-rule-and-enrichment-gate.md), seção 2).
  - Nas outras etapas, a ordem é decidida com as fatias delas.
- **Idempotência de aplicação ao Order:** `resultId` é a chave — a gravação na `order_update_event` descarta silenciosamente uma mensagem com `resultId` que já está lá, sem erro e sem DLT ([ADR order/0021](../../order/docs/adr/0021-applying-data-enrichment-results.md), revisão de 2026-12-05).
- **Compensação parcial:** `release-stock-reservation` aceita uma lista de itens, e a Hold Conversion recebe valor — as duas operam sobre parte do efeito colateral, não só sobre o todo. Necessário porque um item pode sair do pedido na reverificação de Product Status da Invoice Generation, depois de crédito e estoque comprometidos ([ADR order/0018](../../order/docs/adr/0018-order-shrinkage-at-invoice.md)).
- **Idempotência de compensação:** `creditHoldId`/`stockReservationId` são as chaves — a ação compensatória (`release-credit-hold`, `release-stock-reservation`) recebe o ID da reserva/hold a liberar; liberar um ID já liberado é no-op no MS dono (Contabil/Stock), não erro. Resolve a lacuna de idempotência apontada como risco no PRD.
- **Dead letter:** um tópico `.dlt` por tópico de resultado (ex: `order.stock-validation.result.dlt`) — ver ADR raiz 0005. Classificador transitória/permanente com default para permanente (ADR order/0007): só `TransientDataAccessException` e timeout do Apicurio contam como transitório (retry curto, 3x, 200ms/500ms/1s); tudo mais — deserialização Avro, `orderId` inexistente, exceção não listada — vai direto ao DLT. Resolução manual, fora de escopo automatizar. Falha ao aplicar no Order uma linha que já está na staging não vai ao DLT: a linha fica marcada como falha na `order_update_event` ([ADR order/0021](../../order/docs/adr/0021-applying-data-enrichment-results.md), revisão de 2026-12-05).

## Testing

- **Contract test:** schema Avro de cada tópico versionado no Apicurio Registry. Mecanismo de validação em CI desenhado só pro lado que MS Order publica (os 7 tópicos `.dlt`, via envelope genérico único — ver [ADR order/0020](../../order/docs/adr/0020-dlt-envelope-schema-and-apicurio-ci-check.md)); os 7 tópicos de resultado listados acima são consumidos via `GenericRecord` resolvido em runtime contra o Apicurio, sem `.avsc` local nem CI aplicável do lado de MS Order — a validação de schema deles é responsabilidade de CI das 7 MS de dado (fora deste repo, gray area).
- **Integration test:** o lado do MS Order da Data Enrichment é testado sem cluster, em PostgreSQL 18.7 e Kafka embutidos; o ponta a ponta depende do Conductor no cluster (item 10 das partes cinzentas do PRD, [ADR order/0021](../../order/docs/adr/0021-applying-data-enrichment-results.md)).
