import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

// Banco próprio do Customers (cadastro lido pelo worker) e o produtor Avro.
// Sem Jib: a imagem fica no DE-7d.

apply(plugin = "org.jetbrains.kotlin.plugin.jpa")

dependencies {
    "implementation"("org.springframework.boot:spring-boot-starter-data-jpa")
    "implementation"("org.apache.avro:avro:1.11.4")
    "implementation"("org.apache.kafka:kafka-clients")
    "implementation"(libs.flyway.core)

    "runtimeOnly"(libs.postgresql)
    "runtimeOnly"(libs.flyway.database.postgresql)

    "testRuntimeOnly"(libs.h2)
    "testImplementation"(platform(libs.embedded.postgres.binaries.bom))
    "testImplementation"(libs.embedded.postgres)
    "testImplementation"("org.junit.platform:junit-platform-launcher")
    "testImplementation"("org.springframework.kafka:spring-kafka-test")
}

// A zonky pede commons-lang3 3.22.0; o BOM do Spring fixa 3.14.0.
configurations["testRuntimeClasspath"].resolutionStrategy {
    eachDependency {
        if (requested.group == "org.apache.commons" && requested.name == "commons-lang3") {
            useVersion("3.22.0")
        }
    }
}

// O `check` continua em H2: a task `test` não roda `integration` nem `kafka`
// (Kafka embutido fica na task `kafkaTest`, issue #50).
tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration", "kafka")
    }
}

val integrationTest = tasks.register<Test>("integrationTest") {
    description = "Roda a suíte do :customers contra um PostgreSQL 18.7 embutido"
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    shouldRunAfter(tasks.named("test"))
    useJUnitPlatform {
        excludeTags("kafka")
    }
    systemProperty("spring.profiles.active", "integration")
    systemProperty("integration.postgres.enabled", "true")
    systemProperty("cucumber.filter.tags", "not @pending")
    systemProperty(
        "embedded.postgres.dir",
        providers.environmentVariable("EMBEDDED_POSTGRES_DIR")
            .orElse(providers.gradleProperty("embedded.postgres.dir"))
            .orElse(layout.buildDirectory.dir("embedded-pg").get().asFile.absolutePath)
            .get(),
    )
}

// Kafka embutido (classes @Tag("kafka")). Fora do `check` e fora do
// `integrationTest`. O exec do JaCoCo fica em arquivo próprio para não
// apagar o do `test`.
val kafkaTest = tasks.register<Test>("kafkaTest") {
    description = "Sobe o Kafka embutido das classes @Tag kafka, sem Postgres"
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("kafka")
        excludeEngines("junit-platform-suite", "cucumber")
    }
    extensions.configure<JacocoTaskExtension> {
        destinationFile = layout.buildDirectory.file("jacoco/kafkaTest.exec").get().asFile
    }
    shouldRunAfter(tasks.named("test"))
}
