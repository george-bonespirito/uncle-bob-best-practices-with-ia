# Resultado da Data Enrichment no MS Order: payload neutro, código de cadastro ausente, `resultId` determinístico e resultado atrasado

O caminho do resultado até o Order já está decidido:

- O worker de cada MS de dado faz polling no Conductor ([ADR raiz 0001](../../../docs/adr/0001-worker-polling-for-processing-steps.md)) e publica num tópico por task ([ADR raiz 0004](../../../docs/adr/0004-one-kafka-topic-per-processing-step.md)).
- O MS Order grava o resultado em `order_update_event`, e um pool com `SKIP LOCKED` o aplica com o `version` do agregado ([ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md) e [0001](0001-optimistic-locking-for-order-writes.md)).
- Cadastro ausente leva o Order a `AWAITING_MASTER_DATA` ([ADR 0011](0011-async-only-enrichment-await-master-data.md)).

A implementação da Data Enrichment começa agora, pelo lado do MS Order e sem cluster: opção A da issue #26, decidida pelo CTO em 2026-12-05. Para isso faltam quatro decisões pequenas que nenhuma dessas ADRs toma, e três specs se contradizem. Esta ADR toma as quatro e acerta as specs.

**Nenhuma ADR aceita é revertida.** A seção 3 corrige o motivo de uma frase da 0011, sem mudar a decisão dela.

## 1. A staging guarda um payload neutro, não Avro

O adapter Kafka converte o `GenericRecord`, resolvido no Apicurio ([ADR raiz 0003](../../../docs/adr/0003-avro-schema-registry-for-kafka-messages.md)), num JSON neutro e grava esse JSON em `order_update_event`. O envelope vai em colunas próprias: `resultId`, `orderId`, `stepType` (inferido do tópico, como manda a ADR raiz 0004), `outcome`, `failureReason`, `attempt` e `occurredAt`.

**Por que:**
- O Avro fica só no adapter ([ADR raiz 0009](../../../docs/adr/0009-interfaces-para-use-cases-e-adapters-de-infra.md)).
- O pool, a regra pura e os testes rodam sem Apicurio. Sem isso, os PRs DE-2 a DE-4 não rodariam sem cluster, e a opção A não existiria.
- Os snapshots no Order continuam colunas `@Embedded`, não JSONB (PRD §7, item 2). O JSON existe só na fila.

**O que custa:**
- O adapter converte cada um dos 3 payloads. Um campo novo no schema só chega ao pool quando o adapter passa a convertê-lo.
- Um erro de conversão é permanente e vai ao DLT antes da staging ([ADR 0007](0007-dlt-exception-classifier.md)).

## 2. Cadastro ausente tem código fixo

Nos 3 tópicos da Data Enrichment, o `failureReason` de cadastro ausente deixa de ser texto livre e passa a ter um valor fixo:

| Tópico | `failureReason` |
|---|---|
| `order.customer-enrichment.result` | `CUSTOMER_NOT_FOUND` |
| `order.product-enrichment.result` | `PRODUCT_NOT_FOUND` |
| `order.pricing.result` | `PRICE_NOT_FOUND` |

- **Só esses três códigos levam o Order a `AWAITING_MASTER_DATA`.** O MS Order compara o código, nunca o texto. Os outros `FAILURE` seguem o que a [ADR raiz 0002](../../../docs/adr/0002-compensating-flow-for-order-processing.md) já decide para etapa hard-blocking, e esta ADR não muda esse caminho.
- **O Order volta a `PROCESSING` só quando nenhuma das 3 tasks tem cadastro ausente pendente**, isto é, quando nenhuma delas tem como último resultado aplicado um `FAILURE` com um desses códigos. Exemplo: faltam o cliente e o produto. Cadastrado o cliente e reexecutada a task dele, o Order continua em `AWAITING_MASTER_DATA` até o produto também aparecer.
- O valor vai como string fixa. Se o schema Avro usa enum é escolha de quem publica (DE-6), desde que os valores sejam esses.

**Por que:** comparar texto quebra em silêncio no dia em que alguém muda a mensagem. Com o código, quebra no teste.

## 3. `resultId` é determinístico

Quem publica, que é o worker do MS de dado, calcula o `resultId` a partir do `workflowTaskId` e do `attempt`, por exemplo como UUID v5 dos dois. O campo continua sendo um UUID, como diz a spec. A mesma tentativa publicada duas vezes gera o mesmo `resultId`, e o MS Order descarta a segunda.

**Por que:**
- O Conductor entrega task pelo menos uma vez, e um worker pode publicar a mesma tentativa duas vezes, por exemplo depois de um erro ambíguo do produtor Kafka.
- Com UUID aleatório, as duas publicações viram dois resultados diferentes, e a dedupe por `resultId` (spec, seção Resilience) nunca acontece.

**Por que o `attempt` entra:** a reexecução, seja o retry automático ou o "retry from failed task" do ops, produz um resultado novo, que precisa passar.
- Se o Conductor gera um `workflowTaskId` novo a cada retry, o `attempt` é redundante e não atrapalha.
- Se não gera, é o `attempt` que separa os dois resultados.
- Qual dos dois casos acontece, o DE-6 confere no Conductor do cluster.

**Precisão sobre a 0011.** A [ADR 0011](0011-async-only-enrichment-await-master-data.md) diz que reexecutar as tasks que já tinham sucesso republicaria resultado "que o `resultId` descartaria como duplicata".
- Com esta regra, o `resultId` não descarta: a reexecução é outra tentativa e tem outro `resultId`.
- Continua inofensivo pela regra da seção 4: o `SUCCESS` já aplicado daquela task não muda.
- A decisão da 0011, de reexecutar só a task que falhou, não muda. Muda só o motivo de ser inofensivo.

## 4. Resultado atrasado não muda o Order

Os tópicos não são particionados por `order_id` ([ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md)), e o pool aplica as linhas em qualquer ordem. Assim, o `FAILURE` da primeira tentativa pode ser aplicado depois do `SUCCESS` da reexecução. Sem regra, o Order voltaria a `AWAITING_MASTER_DATA` com o dado já gravado, enquanto o Conductor segue em frente.

A regra não usa relógio. O `occurredAt` vem de máquinas diferentes, e o envelope não promete ordem.

- **Depois que um `SUCCESS` de uma task foi aplicado ao Order, nenhum resultado posterior dessa task muda o Order.** É o Snapshot "tirado uma vez" do glossário ([`GLOSSARY.md`](../../GLOSSARY.md)).
- **Um `FAILURE` só muda o Order se a mesma task ainda não teve `SUCCESS` aplicado.**
- **Resultado de enriquecimento não muda Order fora de `PROCESSING` e `AWAITING_MASTER_DATA`.** Por exemplo, um Order que a Cancellation humana levou a `CANCELLED`.
- **Resultado ignorado por esta regra conta como tratado.** A linha da staging fecha e não vai ao DLT, porque não é erro.

**O que custa:** o MS Order precisa saber, por Order e por task, se já aplicou um `SUCCESS`. Onde isso fica guardado é decisão do DE-3.

## 5. Consequência para o código: a armadilha do `version` nos itens

A [ADR 0001](0001-optimistic-locking-for-order-writes.md), na nota de escopo, já decide que qualquer escrita em `order_items` incrementa o `version` do agregado. A armadilha está na implementação:

- Product Enrichment e Pricing escrevem só em `order_items`.
- No Hibernate, mudar um `OrderItem` não suja o `Order`, então o `@Version` do Order não sobe sozinho.
- Sem forçar o incremento em toda escrita de item, as duas tasks se apagam **sem conflito nenhum**.

O DE-4 força o incremento (o como é do Developer) e prova com dois testes:
- um teste de controle que mostra a perda sem a trava;
- outro que mostra os dois campos salvos com a trava.

## 6. Acerto das specs

- **`concurrent_processing_steps.feature`:**
  - O Order nasce em `PROCESSING`, e não em `PENDING`. `PENDING` é "workflow ainda não disparado" ([`GLOSSARY.md`](../../GLOSSARY.md)), então nenhum resultado de enriquecimento chega nesse estado.
  - Ganha o cenário Product Enrichment × Pricing, que é o par da seção 5.
- **`partial_fulfillment.feature`, cenário "Produto inexistente e produto inativo têm desfechos opostos":**
  - O envelope diz que o `payload` é nulo quando `outcome=FAILURE`, e o cenário pedia que o mesmo resultado trouxesse a falha do item 1 e o `INACTIVE` do item 2. O envelope fica.
  - O cenário passa a ter dois tempos: o `PRODUCT_NOT_FOUND` leva o Order a `AWAITING_MASTER_DATA`, e o item 2 só vira `NOT_FULFILLED` no `SUCCESS` da reexecução.
- **`docs/specs/processing-steps-kafka-integration.md`:** as linhas de `resultId` e `failureReason` apontam para esta ADR.
- **PRD §7, item 10:** o texto dizia que o worker-polling consome os tópicos de resultado dentro do MS Order. Foi corrigido.

## Alternativas rejeitadas

- **Guardar os bytes Avro na staging.** O pool e os testes dependeriam do Apicurio, e a fila guardaria um formato que só o adapter entende.
- **Reconhecer cadastro ausente pelo texto do `failureReason`.** Quebra em silêncio.
- **Ordenar os resultados por `occurredAt`.** Os relógios são de máquinas diferentes. A regra por estado não precisa de ordem nenhuma.
- **Particionar por `order_id` para ter ordem.** Já foi rejeitado na [ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md), porque eliminaria a concorrência que o projeto existe para exercitar.

## O que fica em aberto

**Quem decide "nenhum item atendido → `CANCELLED`" e para o workflow.**
- O MS Order aplica o resultado da Products e vê que nenhum item ficou `FULFILLED`.
- O Conductor decide se o workflow segue.
- A regra precisa ficar num lugar só, não uma no Kotlin e outra no JSON do workflow.
- Decide-se no DE-7, antes de tirar o `@pending` dos cenários 1 e 3 do `partial_fulfillment.feature`.

Status: accepted

---

## Revisão — 2026-12-05: três acertos de consistência

Revisão de consistência depois do merge, contra as ADRs vizinhas. O corpo acima não é reescrito, mas duas frases dele ficam vencidas pela primeira parte desta revisão:

- "**Nenhuma ADR aceita é revertida.**" Esta revisão reduz o escopo da ADR raiz 0005, com nota datada lá.
- Seção 4: "não vai ao DLT, porque não é erro". Agora nenhuma falha do pool vai ao DLT, seja erro ou não.

### Falha ao aplicar uma linha que já está na staging

A seção 1 guarda na `order_update_event` só o JSON neutro. O DLT supõe a mensagem original: a [ADR raiz 0005](../../../docs/adr/0005-dead-letter-topics-for-order-consumer-failures.md) põe "exceção aplicando no Postgres" entre os casos de DLT, e o envelope da [ADR 0020](0020-dlt-envelope-schema-and-apicurio-ci-check.md) leva `payloadOriginal` em bytes. Uma falha no pool não teria o que mandar ao DLT.

**Decisão: falha depois da staging não vai ao DLT. A linha fica na `order_update_event`, marcada como falha e com o motivo, e é lá que se resolve.**

- **O DLT continua cobrindo o que falha antes da staging, no consumer:** deserialização, gravação da linha e `orderId` inexistente. Ali a mensagem original existe, e o envelope da 0020 não muda.
- **O consumer confere se o `orderId` existe antes de gravar a linha**, para que `orderId` inexistente siga indo ao DLT, como manda a [ADR 0007](0007-dlt-exception-classifier.md). É uma consulta por chave, não regra de negócio, então a [ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md) ("sem lógica de negócio" no consumer) continua valendo.
- **A dedupe por `resultId` acontece na gravação da linha.** Um `resultId` que já está na staging é descartado sem erro e sem DLT, como diz a spec de integração.
- **No pool, o critério é análogo ao da 0007, não o mesmo.** O default é falha permanente:
  - falha transitória volta a linha para a fila, para outra tentativa, até um limite. Conta como transitória a `TransientDataAccessException`, e também o teto de conflito de `version` do caso de uso (DE-3), que a 0007 deixa fora do classificador dela;
  - qualquer outra falha, e a transitória que esgotou o limite, marca a linha como falha;
  - o timeout do Apicurio e os números da 0007 (3 tentativas, 200 ms, 500 ms e 1 s) são do consumer. O limite e o intervalo do pool ficam com quem implementa o DE-4.
- **Resolver é corrigir a causa e devolver a linha à fila.** A linha é a mesma, então a dedupe não atrapalha.

**Por quê:**

- O problema que a raiz 0005 resolve é a mensagem que trava a partition, porque o offset não é confirmado. Depois da staging, o offset já foi confirmado (ADR 0003). Uma linha marcada como falha não trava nada: o pool não a pega de novo.
- A marcação de falha entra na mesma transação do Postgres. Publicar no DLT a partir do pool seria escrever em dois sistemas, e uma queda entre as duas escritas deixa a linha e o DLT em desacordo.
- Reprocessar pelo DLT não funcionaria. A mensagem republicada traz o mesmo `resultId`, que já está na staging, e a gravação a descarta como repetida.

**Alternativa rejeitada:** guardar também os bytes originais na staging, opacos, só para o DLT. Foi a recomendação inicial do Architect no canal. Ela deixa a raiz 0005 e a 0020 sem nota, mas fica com os dois problemas acima: escrita em dois sistemas e reprocessamento que a dedupe descarta.

**O que custa:** a resolução manual passa a ter dois lugares, os tópicos `.dlt` e as linhas com falha da `order_update_event`. Por isso a [ADR raiz 0010](../../../docs/adr/0010-observability-standard.md) ganhou uma métrica para as linhas com falha, separada da profundidade da fila, e o glossário ganhou o termo **Failed Update Event**.

### "Só esses três códigos" vale na Data Enrichment

A seção 2 diz que só `CUSTOMER_NOT_FOUND`, `PRODUCT_NOT_FOUND` e `PRICE_NOT_FOUND` levam o Order a `AWAITING_MASTER_DATA`. A frase vale para os 3 tópicos da Data Enrichment, que é o escopo da seção.

Ela não muda as outras etapas. A [ADR 0014](0014-out-of-stock-cancels-order.md) manda o SKU sem registro de estoque para o mesmo status, e a [ADR 0015](0015-credit-hold-lifecycle.md) manda `Credit Account Not Found` e dá o nome `Stock Record Not Found` ao primeiro caso. Os códigos dessas etapas são decididos com as fatias delas.

As duas ADRs já contradiziam a ADR raiz 0008 e o `app/order/GLOSSARY.md` (verbetes Data Enrichment e Order Status), que dizem que `AWAITING_MASTER_DATA` só acontece na Data Enrichment. Essa contradição é anterior a esta ADR e não é resolvida aqui.

### O caminho até `CANCELLED` já está decidido

"O que fica em aberto" pergunta quem decide "nenhum item atendido → `CANCELLED`". O caminho já está decidido na [ADR 0018](0018-order-shrinkage-at-invoice.md), seção "Pedido inteiro sem itens": quando todos os itens caem na Product Enrichment, o Order vai **direto** a `CANCELLED`, sem `COMPENSATING`, porque crédito e estoque ainda não existem.

Em aberto fica só **onde a regra mora**: no MS Order ou na definição do workflow. O prazo continua o mesmo, antes do DE-7.

---

## Revisão — 2026-12-15: onde mora a regra do `CANCELLED`

Fecha o "O que fica em aberto". A decisão está na [ADR 0022](0022-no-item-fulfilled-rule-and-enrichment-gate.md):

- **A regra mora no MS Order, em Kotlin puro.** Quando aplicar um resultado deixa o Order em `PROCESSING`, com o `SUCCESS` da Product Enrichment já aplicado e nenhum item `FULFILLED`, o Order vai direto a `CANCELLED`. Enquanto espera em `AWAITING_MASTER_DATA`, o Order não é cancelado: a espera da [ADR 0011](0011-async-only-enrichment-await-master-data.md) não muda, e a regra só se aplica quando ela termina.
- **O workflow não conhece a regra.** Ele espera o MS Order num portão, a task `WAIT` `enrichment-applied`, e segue ou termina pelo output `cancelled`.

O corpo acima não muda. Duas consequências tocam esta ADR:

- **Seção 4, terceiro item.** "Resultado de enriquecimento não muda Order fora de `PROCESSING` e `AWAITING_MASTER_DATA`" já cobre o Order que esta regra leva a `CANCELLED`. A Cancellation humana era um exemplo, não a lista toda.
- **Seção 3, "Precisão sobre a 0011".** A ADR 0022, seção 3, acrescenta um detalhe do Conductor: uma task do fork que ainda rodava quando outra falhou é cancelada e roda de novo no retry. Continua inofensivo pela seção 4.
