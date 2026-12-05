# Credit Hold tem três estados; repetir é no-op, e liberar o que já virou dívida é recusa

A [ADR order/0015](../../../order/docs/adr/0015-credit-hold-lifecycle.md) decidiu o ciclo de vida do Credit Hold: ele é criado na Credit Validation, convertido em dívida na emissão da Invoice e liberado só por compensação. A [ADR order/0018](../../../order/docs/adr/0018-order-shrinkage-at-invoice.md) fez a conversão receber um valor e devolver a diferença.

Nenhuma das duas diz o que o Contabil faz quando a mesma operação chega duas vezes, ou quando liberação e conversão chegam para o mesmo hold. Com worker-polling ([ADR raiz 0001](../../../docs/adr/0001-worker-polling-for-processing-steps.md)), qualquer task pode ser entregue mais de uma vez, então isso vai acontecer. A fatia 3 implementa essas regras como código puro, e elas precisam estar decididas antes.

## Decisão

O Credit Hold tem três estados: `ACTIVE`, `CONVERTED` e `RELEASED`. Só um hold `ACTIVE` muda de estado.

| Operação | Hold `ACTIVE` | Hold `CONVERTED` | Hold `RELEASED` | `creditHoldId` desconhecido |
|---|---|---|---|---|
| **Hold Release** | vira `RELEASED`; o valor volta ao Available Credit | **recusa** | no-op | no-op |
| **Hold Conversion** com valor V | vira `CONVERTED`; V vira dívida e a diferença volta ao Available Credit | mesmo V: no-op; V diferente: **recusa** | **recusa** | **recusa** |

Hold Conversion com V maior que o valor do hold também é recusa. O Order Total só diminui depois do enriquecimento ([ADR order/0013](../../../order/docs/adr/0013-order-total-derived-and-price-frozen-at-enrichment.md) e 0018), então uma fatura maior que o hold é erro de quem chamou.

## Por que

- **Repetir igual é no-op.** É a regra que a 0015 já dá à liberação, agora estendida à conversão. O retry de uma task que já teve efeito não pode converter duas vezes.
- **Liberar um hold convertido é recusa, não no-op.** O hold convertido já é dívida de uma venda que aconteceu, e a 0015 diz que ele "deixa de ser reversível". Se a compensação chega para ele, a Saga está errada. Com no-op, o pedido terminaria em `CANCELLED` e a dívida continuaria lá, sem ninguém saber. Com recusa, o pedido vai para `COMPENSATION_FAILED`, que alguém vê. É o mesmo critério do hold sem expiração: hold preso alguém percebe, e erro silencioso vira crédito errado.
- **Converter um hold liberado ou desconhecido é recusa.** Seria dívida sem hold, ou seja, venda sem crédito.
- **Liberar um id desconhecido continua no-op**, como no Stock. A compensação pode chegar para um hold que a validação nunca criou, e isso não é erro de quem compensa.

## O que isso custa

- O Contabil guarda o hold depois de liberado ou convertido, com o estado, em vez de apagá-lo. Sem isso, não dá para distinguir as respostas da tabela.
- Uma compensação que chega para um hold convertido leva o pedido a `COMPENSATION_FAILED`, que é resolvido à mão. É o custo escolhido.

## Alternativas rejeitadas

- **Liberar hold convertido como no-op.** É mais simples para a Saga, mas esconde a dívida de um pedido cancelado.
- **Desfazer a conversão ao liberar, como um estorno.** A Invoice é terminal ([ADR order/0016](../../../order/docs/adr/0016-invoice-is-internal-and-terminal.md)), e estornar a dívida seria a regra de estorno que a 0016 recusou.

## O que fica em aberto

**A ordem entre a emissão da Invoice e a Hold Conversion.** Elas acontecem em serviços diferentes. A [ADR order/0019](../../../order/docs/adr/0019-invoice-failed-holds-until-human-action.md) diz que a conversão acontece "na" emissão e que, em `INVOICE_FAILED`, o hold está intacto. Entre dois serviços, porém, uma das duas acontece primeiro. Isso precisa ser decidido antes da fatia de orquestração. Esta ADR só garante que o Contabil responde de forma previsível em qualquer ordem.

Status: accepted
