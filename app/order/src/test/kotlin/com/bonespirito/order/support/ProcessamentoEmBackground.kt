package com.bonespirito.order.support

import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionBuilder
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * O teste espera a tarefa do executor acabar, em vez de dormir ou olhar o relógio.
 * A contagem sobe antes de a tarefa entrar na fila e só desce no fim dela.
 */
class ProcessamentoEmBackground {
    private val pendentes = AtomicInteger(0)
    private val trava = ReentrantLock()
    private val ocioso = trava.newCondition()

    fun entrou() {
        pendentes.incrementAndGet()
    }

    fun saiu() {
        trava.withLock {
            if (pendentes.decrementAndGet() == 0) ocioso.signalAll()
        }
    }

    fun aguardaTerminar() {
        trava.withLock {
            while (pendentes.get() != 0) {
                ocioso.await()
            }
        }
    }
}

/** Executor de produção, com a contagem em volta de cada tarefa. */
internal class ExecutorComPortao(
    private val delegate: ExecutorService,
    private val processamento: ProcessamentoEmBackground,
) : AbstractExecutorService() {
    override fun execute(command: Runnable) {
        processamento.entrou()
        delegate.execute {
            try {
                command.run()
            } finally {
                processamento.saiu()
            }
        }
    }

    override fun shutdown() = delegate.shutdown()

    override fun shutdownNow(): MutableList<Runnable> = delegate.shutdownNow()

    override fun isShutdown(): Boolean = delegate.isShutdown

    override fun isTerminated(): Boolean = delegate.isTerminated

    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = delegate.awaitTermination(timeout, unit)
}

/**
 * Troca o executor do contexto de teste depois que o `@Bean` de produção já foi registrado.
 * Assim o cenário não precisa de `Thread.sleep` nem de prazo para ver o lote terminar.
 */
class ProcessamentoEmBackgroundInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(context: ConfigurableApplicationContext) {
        val processamento = ProcessamentoEmBackground()
        context.beanFactory.registerSingleton("processamentoEmBackground", processamento)
        context.addBeanFactoryPostProcessor(TrocaExecutor(processamento))
    }
}

/**
 * Roda depois do registro do `@Bean` de produção. Um `BeanDefinitionRegistryPostProcessor`
 * no mesmo passo que a classe de configuração poderia perder a troca.
 */
private class TrocaExecutor(
    private val processamento: ProcessamentoEmBackground,
) : BeanFactoryPostProcessor {
    override fun postProcessBeanFactory(beanFactory: ConfigurableListableBeanFactory) {
        val registry = beanFactory as BeanDefinitionRegistry
        if (registry.containsBeanDefinition("importBatchExecutor")) {
            registry.removeBeanDefinition("importBatchExecutor")
        }
        val definicao = BeanDefinitionBuilder
            .genericBeanDefinition(ExecutorService::class.java) {
                ExecutorComPortao(Executors.newVirtualThreadPerTaskExecutor(), processamento)
            }
            .setDestroyMethodName("shutdown")
            .beanDefinition
        registry.registerBeanDefinition("importBatchExecutor", definicao)
    }
}
