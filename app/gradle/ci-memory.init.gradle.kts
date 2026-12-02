import org.gradle.api.tasks.testing.Test

// O plugin do Kotlin 2.0 lê isto como propriedade do Gradle antes de compilar.
// O init script roda antes da configuração dos projetos.
System.setProperty("kotlin.compiler.execution.strategy", "in-process")

// Limita o fork de teste no CI. Não há flag de linha de comando para o heap
// do Test; workers, heap do Gradle e Kotlin in-process ficam na chamada.
//
// Orçamento contra o default de 2Gi do LimitRange no Git
// (bonespirito-cluster-k3s-infra a06bb86, bases/woodpecker/agent.yaml).
// Não é o valor vivo do cluster (pedido em devops.app-000001).
// Um fork só, heap 512m. O daemon fica em -Xmx512m e Metaspace 384m
// (o #15 morreu com Metaspace em 160m). Pico estimado: cerca de 1,7 GiB.
gradle.projectsLoaded {
    rootProject.allprojects {
        tasks.withType(Test::class.java).configureEach {
            maxParallelForks = 1
            minHeapSize = "64m"
            maxHeapSize = "512m"
            jvmArgs(
                "-XX:MaxMetaspaceSize=128m",
                "-XX:ReservedCodeCacheSize=48m",
                "-XX:+UseSerialGC",
            )
        }
    }
}
