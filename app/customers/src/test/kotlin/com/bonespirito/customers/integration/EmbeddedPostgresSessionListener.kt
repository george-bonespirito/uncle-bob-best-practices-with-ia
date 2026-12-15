package com.bonespirito.customers.integration

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.junit.platform.launcher.LauncherSession
import org.junit.platform.launcher.LauncherSessionListener
import java.nio.file.Paths

/**
 * Sobe um PostgreSQL 18.7 embutido uma vez por JVM, só quando
 * `integration.postgres.enabled=true`. O `check` continua em H2.
 */
class EmbeddedPostgresSessionListener : LauncherSessionListener {
    private var postgres: EmbeddedPostgres? = null

    override fun launcherSessionOpened(session: LauncherSession) {
        if (System.getProperty("integration.postgres.enabled") != "true") {
            return
        }
        val root = Paths.get(
            System.getProperty("embedded.postgres.dir", Paths.get("build", "embedded-pg").toString()),
        ).toAbsolutePath().normalize()
        val pg = EmbeddedPostgres.builder()
            .setOverrideWorkingDirectory(root.resolve("binaries").toFile())
            .setDataDirectory(root.resolve("data").toFile())
            .setCleanDataDirectory(true)
            .setRegisterShutdownHook(false)
            .start()
        postgres = pg
        System.setProperty("integration.postgres.port", pg.port.toString())
        System.setProperty("integration.postgres.jdbcUrl", pg.getJdbcUrl("postgres", "postgres"))
        System.setProperty("integration.postgres.username", "postgres")
        System.setProperty("integration.postgres.password", "postgres")
    }

    override fun launcherSessionClosed(session: LauncherSession) {
        postgres?.close()
        postgres = null
    }
}
