import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

// Toda a convenção (toolchain, guardrails, thresholds) vem do build raiz.
// Este arquivo existe pro que for específico do MS Order.

// Só o Order tem banco próprio (import_batches, orders, order_items) — Notifications
// não persiste nada, só consome CDC e chama Customers via REST.
apply(plugin = "org.jetbrains.kotlin.plugin.jpa")
apply(plugin = "com.google.cloud.tools.jib")

dependencies {
    "implementation"("org.springframework.boot:spring-boot-starter-data-jpa")
    "implementation"("org.springframework.kafka:spring-kafka")
    "implementation"("org.apache.avro:avro:1.11.4")
    "implementation"("com.fasterxml.jackson.module:jackson-module-kotlin")
    // Actuator expõe /actuator/health (fatia 1: health check do ms-order).
    "implementation"("org.springframework.boot:spring-boot-starter-actuator")
    "implementation"(libs.flyway.core)

    "runtimeOnly"(libs.postgresql)
    "runtimeOnly"(libs.flyway.database.postgresql)

    "testRuntimeOnly"(libs.h2)

    // Postgres 18.7 embutido (zonky), usado pela task `integrationTest` — fora do `check`.
    // O BOM fixa os binários em 18.7 (libs.versions.toml); a lib expõe o EmbeddedPostgres.
    "testImplementation"(platform(libs.embedded.postgres.binaries.bom))
    "testImplementation"(libs.embedded.postgres)
    // LauncherSessionListener (JUnit Platform) para subir/derrubar o Postgres embutido
    // uma vez por JVM — o listener compila contra ele; em runtime já vem no testRuntimeOnly.
    "testImplementation"("org.junit.platform:junit-platform-launcher")
    "testImplementation"("org.springframework.kafka:spring-kafka-test")
}

// A zonky embedded-postgres usa commons-compress 1.28, que precisa de commons-lang3 ≥ 3.18
// (SystemProperties.getUserName(String)); o BOM do Spring Boot gerencia commons-lang3 para
// 3.14.0, que não tem esse método, e derrubaria a extração dos binários. Esta regra devolve
// a versão que a própria zonky declara (3.22.0) — registrada depois da regra do BOM, então
// vence na resolução — e só vale no classpath de teste.
configurations["testRuntimeClasspath"].resolutionStrategy {
    eachDependency {
        if (requested.group == "org.apache.commons" && requested.name == "commons-lang3") {
            useVersion("3.22.0")
        }
    }
}

// Publicação da imagem no GHCR, sem daemon (ADR-026 da infra: o cluster não tem
// Docker em lugar nenhum — Jib builda em camadas e empurra via HTTP direto).
// Tag = CI_COMMIT_SHA quando o Woodpecker executa; `dev` fora do CI.
// Credenciais nunca hardcoded: GHCR_USER/GHCR_TOKEN vêm de env (secret do Woodpecker).
configure<com.google.cloud.tools.jib.gradle.JibExtension> {
    from {
        image = "eclipse-temurin:21-jre-alpine"
    }
    container {
        user = "1000:1000"
        ports = listOf("8080")
    }
    to {
        image = "ghcr.io/george-bonespirito/ms-order:${System.getenv("CI_COMMIT_SHA") ?: "dev"}"
        val user = System.getenv("GHCR_USER")
        val token = System.getenv("GHCR_TOKEN")
        if (user != null && token != null) {
            auth {
                username = user
                password = token
            }
        }
    }
}

// O `check` continua em H2: a task `test` não roda os testes marcados `integration`
// (o PostgresVersionTest só vale quando há um Postgres embutido subido) nem os
// marcados `kafka` (Kafka embutido, task `kafkaTest`, issue #50).
tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration", "kafka")
    }
}

// `integrationTest`: roda a MESMA suíte do :order (mesmas classes de teste, mesmo
// classpath) contra um PostgreSQL 18.7 embutido, subido e derrubado pelo próprio teste.
//  - Não entra no `check` (não depende de nada nem é dependência dele).
//  - Ativa o perfil `integration` -> src/test/resources/application-integration.yml
//    (datasource Postgres).
//  - O EmbeddedPostgresSessionListener (ServiceLoader da JUnit Platform) só sobe o banco
//    quando `integration.postgres.enabled=true`: ele é quem publica a porta e o JDBC URL
//    em system properties, antes de qualquer contexto Spring carregar.
//  - Binários e dados ficam em build/embedded-pg (override: propriedade/system env
//    `embedded.postgres.dir`).
val integrationTest = tasks.register<Test>("integrationTest") {
    description = "Roda a suíte de testes do :order contra um PostgreSQL 18.7 embutido"
    group = "verification"

    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath

    shouldRunAfter(tasks.named("test"))

    // A suíte inteira roda aqui, menos o Kafka embutido: os dois no mesmo
    // processo passariam do que a issue #50 separou.
    useJUnitPlatform {
        excludeTags("kafka")
    }

    systemProperty("spring.profiles.active", "integration")
    systemProperty("integration.postgres.enabled", "true")
    // O junit-platform.properties tira @integration do check (H2). Aqui o cenário roda.
    systemProperty("cucumber.filter.tags", "not @pending")

    // Deixa explícito que os binários/initdb têm de gravar num diretório do workspace,
    // não em /tmp de outro usuário. O valor é repassado para o listener via system property.
    systemProperty("embedded.postgres.dir", providers.environmentVariable("EMBEDDED_POSTGRES_DIR")
        .orElse(providers.gradleProperty("embedded.postgres.dir"))
        .orElse(layout.buildDirectory.dir("embedded-pg").get().asFile.absolutePath)
        .get())
}

// Kafka embutido (as duas classes @Tag("kafka")). Fora do `check` e fora do
// `integrationTest`: cada um abre o próprio processo, e este não liga o Postgres.
// O exec do JaCoCo fica em arquivo próprio para não apagar o do `test`.
val kafkaTest = tasks.register<Test>("kafkaTest") {
    description = "Sobe o Kafka embutido das classes @Tag kafka, sem Postgres"
    group = "verification"

    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath

    useJUnitPlatform {
        includeTags("kafka")
        // A suite do Cucumber não tem a tag e, mesmo assim, o engine dela
        // falha com NoTestsDiscoveredException em vez de ficar de fora.
        excludeEngines("junit-platform-suite", "cucumber")
    }

    extensions.configure<JacocoTaskExtension> {
        destinationFile = layout.buildDirectory.file("jacoco/kafkaTest.exec").get().asFile
    }

    shouldRunAfter(tasks.named("test"))
}
