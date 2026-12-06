package com.bonespirito.order.support

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

class ProcessamentoEmBackgroundTest {

    @Test
    fun `sem tarefa em voo a espera volta na hora`() {
        ProcessamentoEmBackground().aguardaTerminar()
    }

    @Test
    fun `a espera so termina quando a tarefa sai`() {
        val processamento = ProcessamentoEmBackground()
        processamento.entrou()
        val terminou = AtomicBoolean(false)
        val espera = Thread {
            processamento.aguardaTerminar()
            terminou.set(true)
        }
        espera.start()
        while (espera.state != Thread.State.WAITING) {
            assertThat(espera.isAlive).isTrue()
            Thread.onSpinWait()
        }
        assertThat(terminou).isFalse()

        processamento.saiu()
        espera.join()
        assertThat(terminou).isTrue()
    }
}
