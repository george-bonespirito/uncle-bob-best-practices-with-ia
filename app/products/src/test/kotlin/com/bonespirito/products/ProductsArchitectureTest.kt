package com.bonespirito.products

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test

/**
 * ADR order/0006: as decisões de domínio vivem em `domain.policy` e não
 * dependem de Spring nem de JPA (mesma regra dos demais contextos).
 */
class ProductsArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.bonespirito.products")

    @Test
    fun `domain policy nao depende de Spring nem de JPA`() {
        noClasses()
            .that().resideInAPackage("..domain.policy..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "jakarta.persistence..")
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `products nao depende de order`() {
        noClasses()
            .that().resideInAPackage("com.bonespirito.products..")
            .should().dependOnClassesThat().resideInAPackage("com.bonespirito.order..")
            .because("issue #54: products não depende de order em produção")
            .check(classes)
    }

    @Test
    fun `application nao depende de infra`() {
        noClasses()
            .that().resideInAPackage("..application..")
            .should().dependOnClassesThat().resideInAPackage("..infra..")
            .because("ADR 0009: application declara o port, infra implementa o adapter")
            .check(classes)
    }

    @Test
    fun `domain nao depende de application`() {
        noClasses()
            .that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAPackage("..application..")
            .because("ADR 0009: a dependência aponta para dentro, domain é o centro")
            .check(classes)
    }

    @Test
    fun `domain nao depende de infra`() {
        noClasses()
            .that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAPackage("..infra..")
            .because("ADR 0009: a dependência aponta para dentro, domain é o centro")
            .check(classes)
    }
}
