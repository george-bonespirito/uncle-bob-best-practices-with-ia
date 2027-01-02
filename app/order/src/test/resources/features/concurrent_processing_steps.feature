@integration
Feature: Concorrência entre as tasks de Data Enrichment no mesmo Order

  Como sistema
  Quero aplicar o resultado das tasks concorrentes de enriquecimento no mesmo Order
  Para que nenhuma task apague a mudança de outra (lost update)

  # As Processing Steps são sequenciais por pedido (ADR raiz 0008). A concorrência
  # sobre o mesmo Order vive dentro da Data Enrichment, que é um fork-join de
  # Customer Enrichment, Product Enrichment e Pricing.
  # Resultado de enriquecimento só chega com o Order em PROCESSING: PENDING é
  # "workflow ainda não disparado" (GLOSSARY.md). Ver ADR order/0021.

  Scenario: Duas tasks concorrentes de enriquecimento não perdem a escrita uma da outra
    Given um Order "#123" em "PROCESSING" na versão 1
    When a task "Customer Enrichment" e a task "Product Enrichment" reportam resultado para o Order concorrentemente
    Then o customer_snapshot gravado pela task "Customer Enrichment" permanece salvo
    And o product_snapshot gravado pela task "Product Enrichment" também permanece salvo
    And a versão do Order avança em 2, uma vez por escrita aplicada

  # Product Enrichment e Pricing escrevem só em order_items. A versão que protege
  # é a do Order (ADR order/0001, nota de escopo), e ela precisa subir mesmo quando
  # só um item muda. Ver ADR order/0021, seção 5.
  Scenario: Product Enrichment e Pricing escrevem só nos itens e nenhuma perde a escrita da outra
    Given um Order "#123" em "PROCESSING" na versão 1, com 2 itens
    When a task "Product Enrichment" e a task "Pricing" reportam resultado para o Order concorrentemente
    Then o product_snapshot dos 2 itens permanece salvo
    And o unit_price dos 2 itens também permanece salvo
    And a versão do Order avança em 2, uma vez por escrita aplicada

  Scenario: Conflito de versão é resolvido por retry automático, não por perda de dado
    Given um Order "#123" na versão 3
    When duas escritas concorrentes tentam atualizar o Order partindo da versão 3 ao mesmo tempo
    Then uma escrita é aplicada primeiro e o Order avança para versão 4
    And a outra escrita recebe conflito de versão, recarrega o Order na versão 4 e reaplica sua própria mudança
    And nenhuma das duas mudanças é perdida
