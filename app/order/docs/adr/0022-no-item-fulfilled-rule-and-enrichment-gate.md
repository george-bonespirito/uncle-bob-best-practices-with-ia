# Nenhum item atendido: a regra do `CANCELLED` mora no MS Order, e o workflow espera num portão

A [ADR 0021](0021-applying-data-enrichment-results.md) deixou em aberto onde mora a regra "nenhum item atendido → `CANCELLED`": no MS Order ou na definição do workflow. A revisão de 2026-12-05 dela lembrou que o caminho já está decidido na [ADR 0018](0018-order-shrinkage-at-invoice.md): o Order vai direto a `CANCELLED`, sem `COMPENSATING`. O prazo era antes do DE-7 (#34).

Ao fatiar o DE-7, apareceram mais duas perguntas que nenhuma ADR responde:

- **Quando o workflow segue.** O workflow segue para a próxima Processing Step assim que o sub-workflow da Data Enrichment termina. Nesse instante, o MS Order pode ainda não ter aplicado o resultado: o resultado chega pelo Kafka e pela staging ([ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md)), não pelo Conductor.
- **Cadastro ausente no Conductor.** Cadastro ausente faz a task falhar no Conductor, e o Order vai a `AWAITING_MASTER_DATA`. O ops cadastra o dado e faz o *retry from failed task* ([ADR 0011](0011-async-only-enrichment-await-master-data.md)). Nenhuma ADR diz:
  - se a falha é terminal ou passa pelo retry automático;
  - em que status termina o workflow;
  - qual chamada do Conductor faz o *retry from failed task*.

Esta ADR decide as três perguntas. O desenho foi aprovado pelo George em 2026-12-15, a pedido do CTO.

**Nenhuma ADR aceita é revertida.**
- A 0021 ganha uma nota que fecha o "O que fica em aberto".
- A seção 3 dá uma precisão sobre uma frase da 0011, sem mudar a decisão dela.
- A seção 1 não cancela um Order enquanto ele espera em `AWAITING_MASTER_DATA`. A espera da 0011 continua "sem compensar nem cancelar"; ela termina pela condição da 0011, o cadastro e a reexecução, e só então a regra se aplica.

## 1. A regra mora no MS Order, em Kotlin puro

**Regra.** Quando aplicar um resultado deixa o Order em `PROCESSING`, com o `SUCCESS` da Product Enrichment já aplicado e nenhum item `FULFILLED`, o Order vai a `CANCELLED`.
- Isso acontece na mesma transação que aplica o resultado, com o `version` incrementado ([ADR 0001](0001-optimistic-locking-for-order-writes.md)).
- A regra é derivada do estado, não do tipo de resultado que acabou de chegar.

**Dois casos.** Qual dos dois acontece depende da ordem em que o pool aplica os resultados. Essa ordem é qualquer uma ([ADR 0003](0003-kafka-staging-skip-locked-for-processing-results.md) e ADR 0021, seção 4).
- **O Order está em `PROCESSING`** quando o `SUCCESS` da Product Enrichment é aplicado com todos os itens `INACTIVE`.
  - Ele vai a `CANCELLED` nessa mesma aplicação. É o cenário 3 do `partial_fulfillment.feature`.
  - Um `FAILURE` de cadastro ausente aplicado depois é ignorado.
- **O Order está em `AWAITING_MASTER_DATA`** quando o `SUCCESS` da Product Enrichment é aplicado.
  - Ele já estava esperando por outro cadastro, por exemplo o cliente ou um preço, e continua esperando.
  - Quando o dado faltante é cadastrado e a task dele é reexecutada, o Order sai da espera e, na mesma transação, vai a `CANCELLED`.
  - O mesmo vale para o Order que esperava o próprio `PRODUCT_NOT_FOUND`: o `SUCCESS` da reexecução o tira da espera e o cancela na mesma transação.
  - A espera termina pela condição da 0011, e só depois a regra se aplica.
  - O `PROCESSING` intermediário não chega a ser gravado. A linha de `orders` passa de `AWAITING_MASTER_DATA` a `CANCELLED`, e é essa mudança que o CDC vê.

Os testes do DE-7c fixam a ordem de aplicação em cada caso, em vez de supor uma.

**Como o Order vai a `CANCELLED`:**
- **Vai direto, sem `COMPENSATING`,** como manda a ADR 0018: na Data Enrichment não há crédito nem estoque para devolver.
- **Os resultados que chegam depois são ignorados** e contam como tratados. É a regra da ADR 0021, seção 4: resultado de enriquecimento não muda Order fora de `PROCESSING` e `AWAITING_MASTER_DATA`.
- **O workflow não conhece a regra.** Ele só lê a decisão no portão da seção 2.

**Por que no MS Order:**
- É onde o Fulfillment Status dos itens existe ([`GLOSSARY.md`](../../GLOSSARY.md)). O workflow só o veria se a Product Enrichment também o devolvesse no output da task. Esse output viraria um segundo contrato do Products, ao lado do tópico Kafka.
- A regra fica num lugar só, como a 0021 pediu: o Kotlin decide, e o JSON do workflow só segue a decisão.
- A regra pura se testa sem Conductor, como o resto da Data Enrichment do lado do Order.

## 2. O workflow espera o MS Order num portão

O workflow pai ganha, logo depois do `SUB_WORKFLOW` da Data Enrichment, uma task `WAIT` com a referência `enrichment-applied`.

O MS Order completa essa task com o output `cancelled`:
- `false`: o Order está em `PROCESSING`, e o `SUCCESS` das 3 tasks já foi aplicado;
- `true`: o Order está em `CANCELLED`.

Em qualquer outro estado, o MS Order não completa o portão, e o workflow espera.

Depois do portão, um `SWITCH` lê `cancelled`:
- `true`: um `TERMINATE` encerra o workflow com o status de workflow do Conductor `COMPLETED`, não `FAILED`. O Order está em `CANCELLED`; o pedido não falhou, e nada deve compensá-lo (ADR 0018).
- `false`: o workflow segue para a próxima Processing Step. Hoje não há nenhuma, e ele termina.

### Como o sinal chega

- **Depois do commit, nunca dentro da transação.** Chamar o Conductor dentro dela seria escrever em dois sistemas.
- **O sinal é derivado do estado do Order.** O Order guarda se o portão já foi confirmado, e um laço tenta de novo até confirmar.
- **O portão pode ainda não existir quando o MS Order está pronto.** Os 3 resultados podem ser aplicados antes de o sub-workflow terminar, por causa da ordem abaixo. O laço tenta depois.
- **Os 3 workers da Data Enrichment publicam no Kafka antes de reportar ao Conductor,** em todo desfecho, `SUCCESS` ou `FAILURE`. Essa ordem estava só no aceite das issues #33 e #53, e esta ADR a registra, porque o portão depende dela. A ordem nas outras etapas é decidida com as fatias delas.
  - Ao contrário, um worker que caísse entre reportar e publicar deixaria o workflow parado no portão, sem resultado nenhum para o MS Order aplicar.
  - Nesta ordem, o pior caso é publicar duas vezes, e o MS Order já trata isso (ADR 0021, seções 3 e 4).
- **Completar o portão duas vezes é inofensivo.** A segunda chamada encontra a task já completada, e isso conta como confirmado.
- **Workflow terminado sem passar pelo portão também conta como confirmado,** porque não há o que completar.
  - Exemplo: o `SUCCESS` da Product Enrichment levou o Order a `CANCELLED` com o Order em `PROCESSING`.
  - Depois, o cliente faltou, e o workflow terminou `FAILED`.
  - O `FAILURE` do cliente é ignorado, porque o Order já está fora de `PROCESSING` e `AWAITING_MASTER_DATA`.

A chamada é a de atualizar a task pela referência (`POST /api/tasks/{workflowId}/{taskRefName}/{status}`), pela documentação do Conductor OSS. O comportamento no Conductor 3.34.10 do cluster ainda não foi conferido; a prova é do e2e (DE-7e, #61).

### Por que um portão

- **Sem ele, a próxima Processing Step começa sem saber se o MS Order aplicou o resultado.** Hoje isso é inofensivo, porque não há próxima etapa. Com a Credit Validation, o crédito seria avaliado sobre um Order ainda sem preço aplicado, ou sobre um Order que o MS Order está cancelando.
- **O caminho direto da ADR 0018 continua sem corrida.** O Order cancelado na Data Enrichment não chega a nenhuma etapa com efeito colateral.

**Não contraria a [ADR raiz 0001](../../../docs/adr/0001-worker-polling-for-processing-steps.md).**
- O MS Order fala com o Conductor na mesma direção dos workers, pela API dele. O Conductor não chama o MS Order.
- A orquestração continua no workflow. O MS Order só informa um fato do próprio agregado.
- O MS Order já fala com o Conductor para disparar o workflow (DE-7b, #57).

## 3. Cadastro ausente no Conductor

A ADR 0011 decide que o Order espera em `AWAITING_MASTER_DATA` e que o ops reexecuta a task que falhou. Nos termos do Conductor:

- **O worker publica e depois reporta erro terminal.**
  - Publica o `FAILURE` com o código da ADR 0021, seção 2.
  - Depois, reporta a task como `FAILED_WITH_TERMINAL_ERROR`.
  - O retry automático não roda: o cadastro não aparece entre uma tentativa e outra.
- **O sub-workflow e o workflow pai terminam `FAILED`.** A Data Enrichment não tem `failureWorkflow`.
- **A fila de trabalho do ops é o Order em `AWAITING_MASTER_DATA`** (ADR 0011), não a lista de workflows `FAILED` do Conductor. Um workflow `FAILED` cujo Order está `CANCELLED` não é retomado.
- **O ops cadastra o dado e faz o retry do workflow pai com `resumeSubworkflowTasks=true`.** O Conductor retoma o sub-workflow a partir da task que falhou, sem refazer as que já terminaram.
- **O glossário diz que a task "fica travada".** Os `GLOSSARY.md` de Customers, Products e Pricing dizem que a task "fica travada" até o cadastro, e o `GLOSSARY-MAP.md` diz que o cadastro faltando "trava a task". Em termos do Conductor, isso é o workflow `FAILED` à espera do retry. A task não fica viva.

**Precisão sobre a 0011.** A 0011 diz que a reexecução parte "só da task que falhou". Isso vale para as tasks que já tinham terminado.
- Uma task do fork que ainda rodava quando a outra falhou é cancelada pelo Conductor e roda de novo no retry.
- Isso continua inofensivo pela regra da ADR 0021, seção 4: o `SUCCESS` já aplicado daquela task não muda.
- O e2e afirma só o que é determinístico: a task que falhou roda de novo, e nenhuma task que já estava `COMPLETED` antes da falha é reexecutada.

**Restrição para a fatia da Saga** ([ADR raiz 0002](../../../docs/adr/0002-compensating-flow-for-order-processing.md)).
- Um workflow `FAILED` por cadastro ausente não é falha permanente: o glossário diz que cadastro faltando é espera, não cancelamento.
- Quando o workflow pai ganhar um `failureWorkflow`, ou outro gatilho de compensação, ele não pode compensar nem cancelar um Order em `AWAITING_MASTER_DATA`.
- Como distinguir, pelo status do Order ou pelo código, é decisão daquela fatia.

**Fora desta ADR: a falha técnica que esgota as tentativas.**
- Se o worker cai em todas as tentativas, o workflow também termina `FAILED`. Nada é publicado, e o Order fica em `PROCESSING` sem aviso.
- É falha permanente de etapa hard-blocking, e o tratamento é da fatia da Saga.

## O que isso custa

- **O MS Order ganha uma segunda conversa com o Conductor,** além do disparo: um laço, uma marca no Order e uma migration.
- **Cada Order faz mais uma chamada HTTP no fim da Data Enrichment.** Se chega antes do portão, espera a volta do laço.
- **O workflow pai ganha 3 tasks sem trabalho de domínio:** `WAIT`, `SWITCH` e `TERMINATE`.
- **Um Order sem nenhum item `FULFILLED` pode ainda esperar em `AWAITING_MASTER_DATA` se faltar outro cadastro,** quando o `FAILURE` foi aplicado antes do `SUCCESS` da Product Enrichment.
  - O ops cadastra o dado só para ver o pedido cancelado em seguida.
  - Cancelar durante a espera mudaria a 0011 ("sem compensar nem cancelar") e o cenário "O Order espera indefinidamente" do `awaiting_master_data.feature`. Fica para uma nota na 0011, se o George quiser.
- **Os recursos do Conductor citados vêm da documentação do Conductor OSS, não da versão do cluster:**
  - completar a `WAIT` por API;
  - o `resumeSubworkflowTasks`;
  - o cancelamento dos ramos do fork.

  Se algum não funcionar no 3.34.10, esta ADR ganha nota antes de o DE-7 fechar.

## Alternativas rejeitadas

- **A regra no workflow.**
  - Um `SWITCH` ou um script no JSON leria o status dos itens no output da Product Enrichment.
  - O MS Order ainda precisaria levar o Order a `CANCELLED`, então a regra ficaria em dois lugares, que é o que a 0021 quis evitar.
  - O output da task viraria um segundo contrato do Products, ao lado do tópico.
- **Sem portão, com o MS Order encerrando o workflow por API ao cancelar.**
  - O workflow pode já ter começado a próxima etapa quando o MS Order cancela. Com a Credit Validation, haveria hold a compensar, contra o caminho direto da ADR 0018.
  - Também não resolve a etapa seguinte começar antes de o resultado estar aplicado.
- **Uma task `SIMPLE` `enrichment-applied`, com o MS Order como worker.**
  - O MS Order faria polling da task. Enquanto o Order não estivesse pronto, responderia `IN_PROGRESS` com `callbackAfterSeconds`.
  - Vantagens: não há corrida, porque a task só existe depois do sub-workflow, e o Order não precisa de marca.
  - Foi rejeitada por pouco. Cada Order no portão volta ao MS Order a cada intervalo, e a espera ganha esse intervalo. Com a `WAIT`, o MS Order age quando tem o fato.
  - **É a saída se a `WAIT` não puder ser completada por API no 3.34.10,** com nota nesta ADR.
- **O portão dentro do sub-workflow da Data Enrichment.** O sub-workflow é das 3 tasks dos MS de dado, uma por worker (ADR raiz 0001). O portão é do MS Order e fica no workflow pai, junto das Processing Steps que ele libera.

## O que fica em aberto

- **Preço ausente de item que não será atendido.**
  - O Pricing roda em paralelo com a Product Enrichment e não sabe que um produto está `INACTIVE`.
  - Se o preço desse item não existir, o `PRICE_NOT_FOUND` leva o Order a `AWAITING_MASTER_DATA` por um item que não será entregue (ADR 0021, seção 2).
  - Não decidido aqui.
- **Cancellation humana durante a Data Enrichment.**
  - O portão responde `cancelled=true` para qualquer Order em `CANCELLED`.
  - O que a Cancellation faz com o workflow é da fatia dela. Exemplo: o Order em `AWAITING_MASTER_DATA` com o workflow `FAILED`.

## Consequências

- **DE-7c (#59)** implementa as seções 1 e 2:
  - a regra e a transição para `CANCELLED`;
  - o laço do portão;
  - a `WAIT` e o `SWITCH` no JSON do workflow;
  - os cenários 1 e 3 do `partial_fulfillment.feature` fora do `@pending`.

    Enquanto a Credit Validation não existe, os passos "segue para Credit Validation" e "não segue" são provados pelo `cancelled` do portão e pelo ramo do `SWITCH`. Quando a Credit Validation existir, muda a definição do passo, não o texto do cenário.
  - os cenários 3 e 4 do `awaiting_master_data.feature` fora do `@pending`, com Conductor fake. O "não são reexecutadas" do cenário 4 é provado de verdade no DE-7e. O cenário 2 continua `@pending` até existirem a Credit Validation e a Stock Validation.
- **DE-7a (#56)** cria o workflow sem `failureWorkflow`. O portão entra no DE-7c.
- **DE-7e (#61)** prova no cluster os recursos do Conductor citados aqui.
- **A ADR 0021 ganha uma nota** que fecha o "O que fica em aberto" e aponta para esta.
- **Nenhum termo novo no glossário:** o portão é mecanismo do workflow, não conceito do domínio.

Status: accepted
