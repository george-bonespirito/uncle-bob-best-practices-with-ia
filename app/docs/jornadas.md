# Jornadas críticas e testes

Liga cada jornada do Order Processing ao teste que a protege, à camada em que ele roda e ao que ainda está descoberto. Serve para achar o teste certo a partir do código alterado e para decidir onde um teste novo entra.

Estado na main `e72ca47` (2026-12-26). Origem das regras: skill [`testes-e2e-na-era-da-ia`](https://github.com/george-bonespirito/skills/tree/main/testes-e2e-na-era-da-ia).

## Camadas deste repositório

| Camada | Onde roda | Bloqueia |
|---|---|---|
| Regra pura, contrato, Gherkin em H2 | step `check` | merge |
| Kafka embutido | step `kafka-test` | merge |
| PostgreSQL 18.7 embutido | step `integration-test` | merge |
| E2E no cluster | janela de prova, issue [#61](https://github.com/george-bonespirito/uncle-bob-best-practices-with-ia/issues/61) | não existe ainda |
| Imagem implantada | step `verify-deploy` na main | fechamento da issue |

Não há interface web, então nenhuma jornada precisa de browser. O E2E deste sistema entra por `POST /imports/orders` e termina no estado do Order e do workflow no Conductor.

## Catálogo

Caminhos a partir de `app/`. "Irreversível" é o efeito que um rollback de imagem não desfaz.

| Jornada | Código | Testes | Irreversível se quebrar | Descoberto |
|---|---|---|---|---|
| Importar pedidos por planilha | `order/**/infra/web`, `infra/csv`, `ImportOrdersService` | `order/src/test/resources/features/bulk_import.feature` | Order duplicado segue para as etapas seguintes | — |
| Reenviar arquivo, inclusive ao mesmo tempo | `ImportOrdersService`, migração V5 | `order/src/test/kotlin/com/bonespirito/order/infra/web/ConcurrentDuplicateUploadTest.kt`, `order/src/test/kotlin/com/bonespirito/order/integration/ReenvioAposFailedTest.kt` | Order duplicado | — |
| Receber resultado de etapa pelo Kafka | `order/**/infra/kafka` | `order/src/test/kotlin/com/bonespirito/order/infra/kafka/ResultConsumerSemBrokerTest.kt`, `order/src/test/kotlin/com/bonespirito/order/infra/kafka/ResultConsumerEmbeddedTest.kt`, `order/src/test/kotlin/com/bonespirito/order/infra/kafka/ResultConsumerLostOffsetTest.kt` | resultado perdido com o offset já confirmado | Kafka e Apicurio reais (#61) |
| Aplicar resultados concorrentes sem perder escrita | `OrderUpdatePool`, `ApplyProcessingResultService` | `order/src/test/resources/features/concurrent_processing_steps.feature`, `order/src/test/kotlin/com/bonespirito/order/integration/OrderUpdateEventTest.kt`, `order/src/test/kotlin/com/bonespirito/order/integration/ApplyProcessingResultPersistenceTest.kt` | snapshot sobrescrito | linha `CLAIMED` de worker morto (#44) |
| Enriquecer com Customers e Products | `customers/**`, `products/**` | `customers/src/test/resources/features/customer_enrichment.feature`, `products/src/test/resources/features/product_enrichment.feature` | — | Conductor real (#61) |
| Enriquecer com Pricing | `pricing/**` | `pricing/src/test/resources/features/pricing_enrichment.feature` | preço errado congelado no Order | Conductor real (#61) |
| Esperar cadastro ausente e retomar | `DataEnrichment`, `OrderStatusTransition` | `order/src/test/resources/features/awaiting_master_data.feature` | — | retomada, `@pending` (#59, #61) |
| Reservar estoque | `stock/**` | `stock/src/test/resources/features/stock_validation.feature`, `stock/src/test/resources/features/reservation_release.feature` | reserva presa | só regra pura; lado do Order em `@pending` |
| Compensar quando uma etapa falha | ainda sem código | `order/src/test/resources/features/compensating_flow.feature` | crédito ou estoque preso | tudo em `@pending` |
| Avisar o cliente por WhatsApp | `notifications/**` | `notifications/src/test/resources/features/status_change_notification.feature` | mensagem enviada a cliente real | consumo do CDC e envio, `@pending` |

### Contratos entre serviços

Os testes do consumer usam mensagem montada no próprio teste. O que prende essa mensagem ao produtor real:

| Produtor | Contrato com o Order |
|---|---|
| Customers | `order/src/test/kotlin/com/bonespirito/order/infra/kafka/CustomerProducerContractTest.kt` |
| Products | `products/src/test/kotlin/com/bonespirito/products/infra/avro/ProductResultContractTest.kt` |
| Pricing | `pricing/src/test/kotlin/com/bonespirito/pricing/infra/avro/PricingResultContractTest.kt` |

## Onde um teste novo entra

Pare na primeira camada que pega o bug:

1. **Regra pura** em `domain.policy`: decisão, cálculo, transição de status. O Pitest cobre só esta.
2. **Contrato**: campo ou semântica entre produtor e consumer.
3. **Gherkin em H2**: comportamento de um contexto visto de fora.
4. **PostgreSQL ou Kafka embutido**: lock, constraint, transação, offset.
5. **Cluster**: só o que depende de Conductor, Apicurio ou da ligação entre serviços. A issue #61 lista três jornadas; uma quarta precisa dizer por que as camadas de cima não bastam.

## Regras

- **Prova de vermelho.** O PR diz o que foi quebrado e cola a mensagem da asserção. Falha por timeout ou contexto do Spring não conta. Em `domain.policy`, o Pitest vale como prova.
- **Valor esperado vem da ADR, do `.feature` ou da issue**, nunca do que o código devolve hoje.
- **Espera por sinal, não por relógio.** Use `ProcessamentoEmBackground.aguardaTerminar()` ou latch. `Thread.sleep` em teste volta como flake na máquina de um núcleo do CI.
- **Flake é investigado.** Reexecutar o pipeline não resolve. Abra issue com o número do pipeline e a causa, como na #66.
- **Teste desligado** só com `@pending` no Gherkin. O step `jornadas` reprova `@Disabled` e `Assumptions`.
- **Jornada com efeito irreversível** não sai do gate por causa de rollback rápido.

## Manutenção

O PR que cria, move ou apaga teste de uma jornada atualiza a tabela. O step `jornadas` reprova caminho que não existe; a coluna "Descoberto" depende de revisão.
