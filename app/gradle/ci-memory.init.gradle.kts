import org.gradle.api.tasks.testing.Test

// O plugin do Kotlin 2.0 lê isto como propriedade do Gradle antes de compilar.
// O init script roda antes da configuração dos projetos.
System.setProperty("kotlin.compiler.execution.strategy", "in-process")

// Um fork só, sem teto de heap nem de Metaspace. O limite é o do step
// (requests 3Gi, limit 4Gi, o teto reportado pelo devops.infra). O daemon
// fica em -Xmx512m, também sem teto de Metaspace: 160m matou o #15 e 128m
// era o teto deste fork. Medição do Architect no pod, com Metaspace 512m:
// cerca de 2,2 GiB de RSS.
gradle.projectsLoaded {
    rootProject.allprojects {
        tasks.withType(Test::class.java).configureEach {
            maxParallelForks = 1
        }
    }
}
