package com.bonespirito.order.integration

import com.bonespirito.order.application.ApplyProcessingResult
import com.bonespirito.order.application.ApplyProcessingResultService
import com.bonespirito.order.application.InvalidProcessingResult
import com.bonespirito.order.application.OrderUpdatePool
import com.bonespirito.order.application.OrderVersionConflict
import com.bonespirito.order.application.ProcessingResultCommand
import com.bonespirito.order.application.VersionConflictLimitReached
import com.bonespirito.order.application.port.ClaimedUpdate
import com.bonespirito.order.application.port.EnrichmentUnitOfWork
import com.bonespirito.order.application.port.LoadedEnrichment
import com.bonespirito.order.application.port.OrderRepository
import com.bonespirito.order.application.port.OrderUpdateQueue
import com.bonespirito.order.application.port.UpdateEvent
import com.bonespirito.order.application.port.UpdateLineStatus.DONE
import com.bonespirito.order.application.port.UpdateLineStatus.FAILED
import com.bonespirito.order.domain.Order
import com.bonespirito.order.domain.OrderItem
import com.bonespirito.order.domain.OrderStatus.PENDING
import com.bonespirito.order.domain.OrderStatus.PROCESSING
import com.bonespirito.order.domain.SourceOrderReference
import com.bonespirito.order.domain.policy.CustomerSnapshotData
import com.bonespirito.order.domain.policy.EnrichmentOutcome.SUCCESS
import com.bonespirito.order.domain.policy.EnrichmentResult
import com.bonespirito.order.domain.policy.EnrichmentTask.CUSTOMER
import com.bonespirito.order.domain.policy.EnrichmentTask.PRICING
import com.bonespirito.order.domain.policy.EnrichmentTask.PRODUCT
import com.bonespirito.order.domain.policy.EnrichedProductStatus.ACTIVE
import com.bonespirito.order.domain.policy.InvalidEnrichment.CUSTOMER_SNAPSHOT_MISSING
import com.bonespirito.order.domain.policy.PriceLine
import com.bonespirito.order.domain.policy.PriceSnapshot
import com.bonespirito.order.domain.policy.ProductLine
import com.bonespirito.order.domain.policy.ProductSnapshotData
import com.bonespirito.order.infra.persistence.JpaOrderUpdateQueue
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.TransientDataAccessResourceException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionOperations
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A fila e o pool, no adapter real. O H2 do check roda o que não depende da
 * semântica do SKIP LOCKED. A prova das duas travas ao mesmo tempo é
 * `integration` e só roda no PostgreSQL 18.7.
 */
@SpringBootTest
class OrderUpdateEventTest {

    @Autowired
    private lateinit var orders: OrderRepository

    @Autowired
    private lateinit var queue: OrderUpdateQueue

    @Autowired
    private lateinit var pool: OrderUpdatePool

    @Autowired
    private lateinit var service: ApplyProcessingResult

    @Autowired
    private lateinit var work: EnrichmentUnitOfWork

    @Autowired
    private lateinit var transactions: TransactionOperations

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var json: ObjectMapper

    private val endereco = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")
    private val documentoNoUuid = "987.654.321-00"
    private val precoComCartao = "R$ 12,50 cartao 4111111111111111"
    private val quando = Instant.parse("2026-12-08T00:00:00Z")

    @Test
    fun `o mesmo resultId duas vezes deixa uma linha e nao da erro`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())

        assertThat(queue.enqueue(event)).isTrue()
        assertThat(queue.enqueue(event)).isFalse()

        val linha = queue.find(event.command.resultId)!!
        assertThat(linha.status).isEqualTo(com.bonespirito.order.application.port.UpdateLineStatus.PENDING)
        assertThat(linha.applyAttempts).isEqualTo(0)
    }

    @Test
    fun `resultado ignorado fecha a linha e nao muda a version`() {
        val order = orders.save(pedido(PROCESSING))
        service.apply(comando(order.id, UUID.randomUUID(), cliente()))
        val gravado = orders.findById(order.id)!!
        val atrasado = evento(order.id, UUID.randomUUID(), cliente())

        queue.enqueue(atrasado)
        pool.consumeUntilEmpty()

        val atual = orders.findById(order.id)!!
        val linha = queue.find(atrasado.command.resultId)!!
        assertThat(atual.version).isEqualTo(gravado.version)
        assertThat(atual.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(linha.status).isEqualTo(DONE)
        assertThat(work.alreadyApplied(atrasado.command.resultId)).isTrue()
    }

    @Test
    fun `resultado que o caso de uso ja aplicou tambem fecha a linha`() {
        val order = orders.save(pedido(PROCESSING))
        val command = comando(order.id, UUID.randomUUID(), cliente())
        service.apply(command)
        val gravado = orders.findById(order.id)!!

        queue.enqueue(UpdateEvent(command, quando, 1))
        pool.consumeUntilEmpty()

        val atual = orders.findById(order.id)!!
        val linha = queue.find(command.resultId)!!
        assertThat(atual.version).isEqualTo(gravado.version)
        assertThat(atual.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(linha.status).isEqualTo(DONE)
    }

    @Test
    fun `o mesmo resultado ignorado duas vezes ao mesmo tempo nao estoura a chave`() {
        val order = orders.save(pedido(PENDING))
        val event = evento(order.id, UUID.randomUUID(), cliente())
        val prontos = CountDownLatch(2)
        val inseriu = ConcurrentLinkedQueue<Boolean>()
        val erros = ConcurrentLinkedQueue<Throwable>()
        val threads = List(2) {
            Thread {
                try {
                    prontos.countDown()
                    check(prontos.await(10, TimeUnit.SECONDS))
                    inseriu.add(queue.enqueue(event))
                } catch (erro: Throwable) {
                    erros.add(erro)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { assertThat(it.join(Duration.ofSeconds(10))).isTrue() }

        pool.consumeUntilEmpty()

        val atual = orders.findById(order.id)!!
        val linha = queue.find(event.command.resultId)!!
        assertThat(erros).isEmpty()
        assertThat(inseriu.filter { it }).hasSize(1)
        assertThat(atual.version).isEqualTo(order.version)
        assertThat(atual.customerSnapshot).isNull()
        assertThat(linha.status).isEqualTo(DONE)
        assertThat(work.alreadyApplied(event.command.resultId)).isTrue()
    }

    @Test
    fun `falha permanente vira Failed Update Event e o pool nao pega de novo`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), EnrichmentResult(CUSTOMER, SUCCESS))
        queue.enqueue(event)

        pool.consumeUntilEmpty()
        val falha = queue.find(event.command.resultId)!!
        pool.consumeUntilEmpty()
        val deNovo = queue.find(event.command.resultId)!!

        assertThat(falha.status).isEqualTo(FAILED)
        assertThat(falha.applyAttempts).isEqualTo(1)
        assertThat(falha.failureDetail).contains("InvalidProcessingResult")
        assertThat(deNovo.applyAttempts).isEqualTo(1)
        assertThat(deNovo.status).isEqualTo(FAILED)
        assertThat(orders.findById(order.id)!!.version).isEqualTo(order.version)
        assertThat(work.alreadyApplied(event.command.resultId)).isFalse()
    }

    @Test
    fun `devolver a linha que falhou faz o pool aplicar de novo`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), EnrichmentResult(CUSTOMER, SUCCESS))
        queue.enqueue(event)
        pool.consumeUntilEmpty()
        assertThat(queue.find(event.command.resultId)!!.status).isEqualTo(FAILED)

        queue.requeue(event.command.resultId)
        pool.consumeUntilEmpty()

        val linha = queue.find(event.command.resultId)!!
        assertThat(linha.status).isEqualTo(FAILED)
        assertThat(linha.applyAttempts).isEqualTo(2)
        assertThat(linha.failureDetail).contains("InvalidProcessingResult")
    }

    @Test
    fun `falha transitoria volta para a fila e esgota em 3`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())
        queue.enqueue(event)
        val falso = FalhaProgramada(Int.MAX_VALUE) {
            TransientDataAccessResourceException("conexão caiu")
        }
        val local = OrderUpdatePool(queue, falso, transactions)

        local.consumeUntilEmpty()
        val linha = queue.find(event.command.resultId)!!
        local.consumeUntilEmpty()

        assertThat(falso.chamadas.get()).isEqualTo(3)
        assertThat(linha.status).isEqualTo(FAILED)
        assertThat(linha.applyAttempts).isEqualTo(3)
        assertThat(linha.failureDetail).contains("conexão caiu")
        assertThat(queue.find(event.command.resultId)!!.applyAttempts).isEqualTo(3)
    }

    @Test
    fun `teto de conflito de version tambem volta para a fila ate o limite`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())
        queue.enqueue(event)
        val falso = FalhaProgramada(Int.MAX_VALUE) {
            VersionConflictLimitReached(it.resultId, 3, OrderVersionConflict(it.orderId))
        }
        OrderUpdatePool(queue, falso, transactions).consumeUntilEmpty()

        val linha = queue.find(event.command.resultId)!!
        assertThat(falso.chamadas.get()).isEqualTo(3)
        assertThat(linha.status).isEqualTo(FAILED)
        assertThat(linha.applyAttempts).isEqualTo(3)
        assertThat(linha.failureDetail).contains("VersionConflictLimitReached")
    }

    @Test
    fun `transitoria abaixo do limite e aplicada na tentativa seguinte`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())
        queue.enqueue(event)
        val falso = FalhaProgramada(1) { TransientDataAccessResourceException("conexão caiu") }
        OrderUpdatePool(queue, falso, transactions).consumeUntilEmpty()

        val linha = queue.find(event.command.resultId)!!
        assertThat(falso.chamadas.get()).isEqualTo(2)
        assertThat(linha.status).isEqualTo(DONE)
        assertThat(linha.applyAttempts).isEqualTo(2)
        assertThat(linha.failureDetail).isNull()
    }

    @Test
    fun `requeue de uma linha corrigida e aplicada e fechada`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())
        queue.enqueue(event)
        val falso = FalhaProgramada(1) {
            InvalidProcessingResult(it.resultId, CUSTOMER_SNAPSHOT_MISSING)
        }
        val local = OrderUpdatePool(queue, falso, transactions)
        local.consumeUntilEmpty()
        assertThat(queue.find(event.command.resultId)!!.status).isEqualTo(FAILED)

        queue.requeue(event.command.resultId)
        local.consumeUntilEmpty()

        val linha = queue.find(event.command.resultId)!!
        assertThat(falso.chamadas.get()).isEqualTo(2)
        assertThat(linha.status).isEqualTo(DONE)
        assertThat(linha.failureDetail).isNull()
    }

    @Test
    fun `com o bump product e pricing gravam os dois e a linha registra 2 tentativas`() {
        val order = orders.save(pedido(PROCESSING))
        val inicio = orders.findById(order.id)!!.version
        val productId = UUID.randomUUID()
        val pricingId = UUID.randomUUID()
        queue.enqueue(evento(order.id, productId, produto(order), quando))
        queue.enqueue(evento(order.id, pricingId, preco(order), quando.plusSeconds(1)))
        val reivindicadas = mutableListOf<ClaimedUpdate>()
        repeat(2) {
            val linha = transactions.execute<ClaimedUpdate?> { queue.claim() }
            assertThat(linha).isNotNull
            reivindicadas.add(linha!!)
        }
        val corrida = ApplyProcessingResultService(BarreiraNaLeitura(work, 2), transactions)
        val local = OrderUpdatePool(queue, corrida, transactions)
        val erros = ConcurrentLinkedQueue<Throwable>()
        val threads = reivindicadas.map { linha ->
            Thread {
                runCatching { local.applyClaimed(linha) }.onFailure { erros.add(it) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { assertThat(it.join(Duration.ofSeconds(10))).isTrue() }

        val atual = orders.findById(order.id)!!
        val tentativas = listOf(productId, pricingId).map { queue.find(it)!! }
        assertThat(erros).isEmpty()
        assertThat(atual.version).isEqualTo(inicio + 2)
        assertThat(atual.items).allSatisfy {
            assertThat(it.productSnapshot?.name).isEqualTo("Nome ${it.sku}")
            assertThat(it.productSnapshot?.category).isEqualTo("Cat")
            assertThat(it.unitPrice).isEqualByComparingTo("12.50")
            assertThat(it.currency).isEqualTo("BRL")
        }
        assertThat(tentativas.map { it.status }).containsOnly(DONE)
        assertThat(tentativas.map { it.applyAttempts }).containsExactlyInAnyOrder(1, 2)
    }

    @Test
    fun `o drain em virtual threads aplica as duas linhas`() {
        val primeiro = orders.save(pedido(PROCESSING))
        val segundo = orders.save(pedido(PROCESSING))
        queue.enqueue(evento(primeiro.id, UUID.randomUUID(), cliente(), quando))
        queue.enqueue(evento(segundo.id, UUID.randomUUID(), cliente(), quando.plusSeconds(1)))

        pool.drain()

        assertThat(orders.findById(primeiro.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(orders.findById(segundo.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(orders.findById(primeiro.id)!!.version).isEqualTo(primeiro.version + 1)
        assertThat(orders.findById(segundo.id)!!.version).isEqualTo(segundo.version + 1)
    }

    @Tag("integration")
    @Test
    fun `products e pricing ficam travados ao mesmo tempo no PostgreSQL`() {
        val order = orders.save(pedido(PROCESSING))
        val productId = UUID.randomUUID()
        val pricingId = UUID.randomUUID()
        queue.enqueue(evento(order.id, productId, produto(order), quando))
        queue.enqueue(evento(order.id, pricingId, preco(order), quando.plusSeconds(1)))
        val ids = ConcurrentLinkedQueue<UUID>()
        val segurando = CountDownLatch(2)
        val soltar = CountDownLatch(1)
        val erros = ConcurrentLinkedQueue<Throwable>()
        val threads = List(2) {
            Thread {
                try {
                    transactions.executeWithoutResult {
                        val linha = queue.claim()
                        check(linha != null) { "não havia linha pendente para travar" }
                        ids.add(linha.command.resultId)
                        segurando.countDown()
                        check(segurando.await(10, TimeUnit.SECONDS)) {
                            "a outra linha não ficou travada ao mesmo tempo"
                        }
                        check(soltar.await(10, TimeUnit.SECONDS))
                    }
                } catch (erro: Throwable) {
                    erros.add(erro)
                    segurando.countDown()
                }
            }
        }
        threads.forEach { it.start() }
        assertThat(segurando.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(ids).containsExactlyInAnyOrder(productId, pricingId)
        soltar.countDown()
        threads.forEach { assertThat(it.join(Duration.ofSeconds(10))).isTrue() }
        assertThat(erros).isEmpty()
    }

    @Test
    fun `json ilegivel na frente vira FAILED e a linha de tras e aplicada`() {
        val ruim = orders.save(pedido(PROCESSING))
        val boa = orders.save(pedido(PROCESSING))
        val ruimId = UUID.randomUUID()
        val boaId = UUID.randomUUID()
        gravarLinha(ruim.id, ruimId, quando, "CUSTOMER", """{"nada": true}""")
        queue.enqueue(evento(boa.id, boaId, cliente(), quando.plusSeconds(1)))

        pool.consumeUntilEmpty()

        val linhaRuim = queue.find(ruimId)!!
        val linhaBoa = queue.find(boaId)!!
        assertThat(linhaRuim.status).isEqualTo(FAILED)
        assertThat(linhaRuim.applyAttempts).isEqualTo(1)
        assertThat(linhaRuim.failureDetail).contains("task")
        assertThat(linhaBoa.status).isEqualTo(DONE)
        assertThat(orders.findById(boa.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(orders.findById(ruim.id)!!.customerSnapshot).isNull()

        pool.consumeUntilEmpty()
        val deNovo = queue.find(ruimId)!!
        assertThat(deNovo.status).isEqualTo(FAILED)
        assertThat(deNovo.applyAttempts).isEqualTo(1)
    }

    @Test
    fun `linha ilegivel no meio da fila nao segura as outras`() {
        val antes = orders.save(pedido(PROCESSING))
        val meio = orders.save(pedido(PROCESSING))
        val depois = orders.save(pedido(PROCESSING))
        val antesId = UUID.randomUUID()
        val meioId = UUID.randomUUID()
        val depoisId = UUID.randomUUID()
        queue.enqueue(evento(antes.id, antesId, cliente(), quando))
        gravarLinha(meio.id, meioId, quando.plusSeconds(1), "NAO_EXISTE", null)
        queue.enqueue(evento(depois.id, depoisId, cliente(), quando.plusSeconds(2)))

        pool.consumeUntilEmpty()

        assertThat(queue.find(antesId)!!.status).isEqualTo(DONE)
        assertThat(orders.findById(antes.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        val linhaMeio = queue.find(meioId)!!
        assertThat(linhaMeio.status).isEqualTo(FAILED)
        assertThat(linhaMeio.applyAttempts).isEqualTo(1)
        assertThat(linhaMeio.failureDetail).contains("NAO_EXISTE")
        assertThat(queue.find(depoisId)!!.status).isEqualTo(DONE)
        assertThat(orders.findById(depois.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `payload json null na frente vira FAILED e a linha de tras e aplicada`() {
        val ruim = orders.save(pedido(PROCESSING))
        val boa = orders.save(pedido(PROCESSING))
        val ruimId = UUID.randomUUID()
        val boaId = UUID.randomUUID()
        gravarLinha(ruim.id, ruimId, quando, "CUSTOMER", "null")
        queue.enqueue(evento(boa.id, boaId, cliente(), quando.plusSeconds(1)))

        pool.consumeUntilEmpty()

        val linhaRuim = queue.find(ruimId)!!
        val linhaBoa = queue.find(boaId)!!
        assertThat(linhaRuim.status).isEqualTo(FAILED)
        assertThat(linhaRuim.applyAttempts).isEqualTo(1)
        assertThat(linhaRuim.failureDetail).contains("payload")
        assertThat(linhaBoa.status).isEqualTo(DONE)
        assertThat(orders.findById(boa.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        assertThat(orders.findById(ruim.id)!!.customerSnapshot).isNull()

        pool.consumeUntilEmpty()
        val deNovo = queue.find(ruimId)!!
        assertThat(deNovo.status).isEqualTo(FAILED)
        assertThat(deNovo.applyAttempts).isEqualTo(1)
    }

    @Test
    fun `payload json null no meio da fila nao segura as outras`() {
        val antes = orders.save(pedido(PROCESSING))
        val meio = orders.save(pedido(PROCESSING))
        val depois = orders.save(pedido(PROCESSING))
        val antesId = UUID.randomUUID()
        val meioId = UUID.randomUUID()
        val depoisId = UUID.randomUUID()
        queue.enqueue(evento(antes.id, antesId, cliente(), quando))
        gravarLinha(meio.id, meioId, quando.plusSeconds(1), "CUSTOMER", "null")
        queue.enqueue(evento(depois.id, depoisId, cliente(), quando.plusSeconds(2)))

        pool.consumeUntilEmpty()

        assertThat(queue.find(antesId)!!.status).isEqualTo(DONE)
        assertThat(orders.findById(antes.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
        val linhaMeio = queue.find(meioId)!!
        assertThat(linhaMeio.status).isEqualTo(FAILED)
        assertThat(linhaMeio.applyAttempts).isEqualTo(1)
        assertThat(linhaMeio.failureDetail).contains("payload")
        assertThat(queue.find(depoisId)!!.status).isEqualTo(DONE)
        assertThat(orders.findById(depois.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `motivo da conversao nomeia o campo e nao repete o valor`() {
        val documento = orders.save(pedido(PROCESSING))
        val preco = orders.save(pedido(PROCESSING))
        val boa = orders.save(pedido(PROCESSING))
        val documentoId = UUID.randomUUID()
        val precoId = UUID.randomUUID()
        val boaId = UUID.randomUUID()
        gravarLinha(
            documento.id,
            documentoId,
            quando,
            "CUSTOMER",
            """
            {"task":"CUSTOMER","outcome":"SUCCESS","customer":{"legalName":"Fulana Sigilosa","document":"123.456.789-09","defaultDeliveryAddressId":"$documentoNoUuid"}}
            """.trimIndent(),
        )
        gravarLinha(
            preco.id,
            precoId,
            quando.plusSeconds(1),
            "PRICING",
            """
            {"task":"PRICING","outcome":"SUCCESS","prices":[{"sku":"SKU-1","price":{"unitPrice":"$precoComCartao","currency":"BRL"}}]}
            """.trimIndent(),
        )
        queue.enqueue(evento(boa.id, boaId, cliente(), quando.plusSeconds(2)))

        pool.consumeUntilEmpty()

        val linhaDocumento = queue.find(documentoId)!!
        val linhaPreco = queue.find(precoId)!!
        assertThat(linhaDocumento.status).isEqualTo(FAILED)
        assertThat(linhaDocumento.applyAttempts).isEqualTo(1)
        assertThat(linhaDocumento.failureDetail).contains("defaultDeliveryAddressId")
        assertThat(linhaDocumento.failureDetail).doesNotContain(documentoNoUuid)
        assertThat(linhaDocumento.failureDetail).doesNotContain("123.456.789-09")
        assertThat(linhaDocumento.failureDetail).doesNotContain("Fulana Sigilosa")
        assertThat(linhaPreco.status).isEqualTo(FAILED)
        assertThat(linhaPreco.applyAttempts).isEqualTo(1)
        assertThat(linhaPreco.failureDetail).contains("unitPrice")
        assertThat(linhaPreco.failureDetail).doesNotContain(precoComCartao)
        assertThat(linhaPreco.failureDetail).doesNotContain("4111111111111111")
        assertThat(queue.find(boaId)!!.status).isEqualTo(DONE)
        assertThat(orders.findById(boa.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `json sem products e prices ainda aplica o cliente`() {
        val order = orders.save(pedido(PROCESSING))
        val resultId = UUID.randomUUID()
        gravarLinha(
            order.id,
            resultId,
            quando,
            "CUSTOMER",
            """
            {"task":"CUSTOMER","outcome":"SUCCESS","customer":{
            "legalName":"Ada","document":"12345678901","defaultDeliveryAddressId":"$endereco"}}
            """.trimIndent().replace("\n", ""),
        )

        pool.consumeUntilEmpty()

        val linha = queue.find(resultId)!!
        assertThat(linha.status).isEqualTo(DONE)
        assertThat(orders.findById(order.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    @Test
    fun `resultId repetido na mesma transacao deixa uma linha`() {
        val order = orders.save(pedido(PROCESSING))
        val event = evento(order.id, UUID.randomUUID(), cliente())

        transactions.executeWithoutResult {
            assertThat(queue.enqueue(event)).isTrue()
            assertThat(queue.enqueue(event)).isFalse()
            val total = jdbc.queryForObject(
                "select count(*) from order_update_event where result_id = ?",
                Int::class.java,
                event.command.resultId,
            )
            assertThat(total).isEqualTo(1)
        }

        assertThat(queue.find(event.command.resultId)!!.status).isEqualTo(
            com.bonespirito.order.application.port.UpdateLineStatus.PENDING,
        )
        pool.consumeUntilEmpty()
    }

    @Test
    fun `motivo nao repete texto json entre colchetes`() {
        val order = orders.save(pedido(PROCESSING))
        val resultId = UUID.randomUUID()
        val documento = "12345678909"
        gravarLinha(order.id, resultId, quando, "CUSTOMER", "\"[\\\"$documento\\\"]\"")

        pool.consumeUntilEmpty()

        val linha = queue.find(resultId)!!
        assertThat(linha.status).isEqualTo(FAILED)
        assertThat(linha.failureDetail).doesNotContain(documento)
        assertThat(linha.failureDetail).contains("payload")
    }

    @Test
    fun `erro de banco na leitura nao marca a linha como ilegivel`() {
        val order = orders.save(pedido(PROCESSING))
        val resultId = UUID.randomUUID()
        queue.enqueue(evento(order.id, resultId, cliente()))
        val fila = JpaOrderUpdateQueue(JdbcLeituraIndisponivel(jdbc.dataSource!!), json, transactionManager)

        assertThatThrownBy {
            transactions.executeWithoutResult { fila.claim() }
        }.isInstanceOf(TransientDataAccessResourceException::class.java)

        val linha = queue.find(resultId)!!
        assertThat(linha.status).isEqualTo(com.bonespirito.order.application.port.UpdateLineStatus.PENDING)
        assertThat(linha.applyAttempts).isEqualTo(0)
        assertThat(linha.failureDetail).isNull()

        pool.consumeUntilEmpty()
        val aplicada = queue.find(resultId)!!
        assertThat(aplicada.status).isEqualTo(DONE)
        assertThat(aplicada.applyAttempts).isEqualTo(1)
        assertThat(orders.findById(order.id)!!.customerSnapshot?.legalName).isEqualTo("Ada")
    }

    private fun gravarLinha(
        orderId: UUID,
        resultId: UUID,
        occurredAt: Instant,
        stepType: String,
        payload: String?,
    ) {
        jdbc.update(
            """
            INSERT INTO order_update_event (
                result_id, order_id, step_type, outcome, failure_reason, attempt,
                occurred_at, payload, line_status, apply_attempts
            ) VALUES (?, ?, ?, 'SUCCESS', NULL, 1, ?, ?, 'PENDING', 0)
            """,
            resultId,
            orderId,
            stepType,
            Timestamp.from(occurredAt),
            payload,
        )
    }

    private fun cliente() = EnrichmentResult(
        CUSTOMER,
        SUCCESS,
        customer = CustomerSnapshotData("Ada", "12345678901", endereco),
    )

    private fun produto(order: Order) = EnrichmentResult(
        PRODUCT,
        SUCCESS,
        products = order.items.map {
            ProductLine(it.sku, ProductSnapshotData("Nome ${it.sku}", "Cat"), ACTIVE)
        },
    )

    private fun preco(order: Order) = EnrichmentResult(
        PRICING,
        SUCCESS,
        prices = order.items.map { PriceLine(it.sku, PriceSnapshot(BigDecimal("12.50"), "BRL")) },
    )

    private fun comando(orderId: UUID, resultId: UUID, result: EnrichmentResult) =
        ProcessingResultCommand(resultId, orderId, result)

    private fun evento(
        orderId: UUID,
        resultId: UUID,
        result: EnrichmentResult,
        occurredAt: Instant = quando,
    ) = UpdateEvent(comando(orderId, resultId, result), occurredAt, 1)

    private fun pedido(status: com.bonespirito.order.domain.OrderStatus): Order = Order(
        sourceOrderReference = SourceOrderReference("SAP", "DE4-${UUID.randomUUID()}"),
        customerId = UUID.randomUUID(),
        orderCreatedAt = quando,
        status = status,
    ).also { order ->
        order.items.add(OrderItem(order = order, sku = "SKU-1", quantity = 1))
        order.items.add(OrderItem(order = order, sku = "SKU-2", quantity = 1))
    }

    private class JdbcLeituraIndisponivel(dataSource: javax.sql.DataSource) : JdbcTemplate(dataSource) {
        override fun <T> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): List<T> {
            if (sql.contains("payload")) {
                throw TransientDataAccessResourceException("banco indisponível")
            }
            return super.query(sql, rowMapper, *args)
        }
    }

    private class FalhaProgramada(
        private val falhas: Int,
        private val erro: (ProcessingResultCommand) -> RuntimeException,
    ) : ApplyProcessingResult {
        val chamadas = AtomicInteger(0)

        override fun apply(command: ProcessingResultCommand): Int {
            val vez = chamadas.incrementAndGet()
            if (vez <= falhas) {
                throw erro(command)
            }
            return vez
        }
    }

    private class BarreiraNaLeitura(
        private val delegate: EnrichmentUnitOfWork,
        private val parties: Int,
    ) : EnrichmentUnitOfWork by delegate {
        private val leituras = AtomicInteger(0)
        private val latch = CountDownLatch(parties)

        override fun load(orderId: UUID): LoadedEnrichment? {
            val loaded = delegate.load(orderId)
            if (leituras.getAndIncrement() < parties) {
                latch.countDown()
                check(latch.await(10, TimeUnit.SECONDS)) { "a outra escrita não chegou na leitura" }
            }
            return loaded
        }
    }
}
