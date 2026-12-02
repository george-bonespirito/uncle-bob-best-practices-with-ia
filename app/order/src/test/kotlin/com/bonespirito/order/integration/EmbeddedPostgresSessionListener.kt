package com.bonespirito.order.integration

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.junit.platform.launcher.LauncherSession
import org.junit.platform.launcher.LauncherSessionListener
import java.nio.file.Paths

/**
 * Sobe um PostgreSQL 18.7 embutido uma única vez por JVM, antes de qualquer teste, e o
 * derruba ao fim da sessão da JUnit Platform. É descoberto por ServiceLoader
 * (META-INF/services/org.junit.platform.launcher.LauncherSessionListener) e só age quando
 * `integration.postgres.enabled=true` — isto é, apenas na task `integrationTest`, nunca no
 * `check` (que continua em H2).
 *
 * Binários e dados ficam dentro de `build/embedded-pg` (override pela propriedade/env
 * `embedded.postgres.dir`), nunca em `/tmp` de outro usuário: o step do Woodpecker roda
 * como uid 1000 e só o workspace é garantidamente gravável. A porta é livre e aleatória
 * (o builder da zonky usa `ServerSocket(0)`), então Developer e QA rodam ao mesmo tempo.
 */
class EmbeddedPostgresSessionListener : LauncherSessionListener {

    private var postgres: EmbeddedPostgres? = null

    override fun launcherSessionOpened(session: LauncherSession) {
        if (System.getProperty("integration.postgres.enabled") != "true") return

        val root = Paths.get(
            System.getProperty("embedded.postgres.dir", Paths.get("build", "embedded-pg").toString()),
        ).toAbsolutePath().normalize()

        val pg = EmbeddedPostgres.builder()
            // Binários extraídos para build/embedded-pg/binaries.
            .setOverrideWorkingDirectory(root.resolve("binaries").toFile())
            // initdb/dados em build/embedded-pg/data (removido no close).
            .setDataDirectory(root.resolve("data").toFile())
            .setCleanDataDirectory(true)
            .setRegisterShutdownHook(false)
            .start()

        postgres = pg

        // Publica para o application-integration.yml (perfil `integration`) e para os testes.
        System.setProperty("integration.postgres.port", pg.port.toString())
        System.setProperty("integration.postgres.jdbcUrl", pg.getJdbcUrl("postgres", "postgres"))
        System.setProperty("integration.postgres.username", "postgres")
        System.setProperty("integration.postgres.password", "postgres")
    }

    override fun launcherSessionClosed(session: LauncherSession) {
        postgres?.let { pg ->
            try {
                pg.close()
            } finally {
                postgres = null
            }
        }
    }
}
