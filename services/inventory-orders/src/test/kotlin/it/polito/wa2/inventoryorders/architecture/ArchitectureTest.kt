package it.polito.wa2.inventoryorders.architecture

import com.tngtech.archunit.base.DescribedPredicate.not
import com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import it.polito.wa2.inventoryorders.seats.service.SeatService
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/** The rules of ADR-0007 on layers and features, checked on the compiled classes of the service. */
@Tag("architecture")
class ArchitectureTest {
    private val base = "it.polito.wa2.inventoryorders"

    // Only the production classes: a test may use any layer
    private val classes =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages(base)

    // ---- Layers ----

    @Test
    fun `handlers do not depend on stores`() {
        noClasses()
            .that()
            .resideInAPackage("..handler..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..store..")
            .check(classes)
    }

    @Test
    fun `services do not depend on handlers or stores`() {
        noClasses()
            .that()
            .resideInAPackage("..service..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("..handler..", "..store..")
            .check(classes)
    }

    @Test
    fun `domain does not depend on the other layers`() {
        noClasses()
            .that()
            .resideInAPackage("..domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("..service..", "..handler..", "..store..")
            .check(classes)
    }

    @Test
    fun `domain does not depend on frameworks`() {
        noClasses()
            .that()
            .resideInAPackage("..domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework..",
                "jakarta..",
                "com.fasterxml.jackson..",
                "tools.jackson..",
                "org.hibernate..",
            ).check(classes)
    }

    @Test
    fun `JPA stays in the stores`() {
        noClasses()
            .that()
            .resideOutsideOfPackage("..store..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "jakarta.persistence..",
                "org.hibernate.annotations..",
                "org.hibernate.type..",
                "org.springframework.data..",
            ).check(classes)
    }

    // ---- Features: orders may use seats, nothing else crosses a feature ----

    @Test
    fun `common does not depend on any feature`() {
        noClasses()
            .that()
            .resideInAPackage("$base.common..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$base.seats..", "$base.orders..", "$base.sales..")
            .check(classes)
    }

    @Test
    fun `seats does not depend on other features`() {
        noClasses()
            .that()
            .resideInAPackage("$base.seats..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$base.orders..", "$base.sales..")
            .check(classes)
    }

    @Test
    fun `orders uses seats only through SeatService`() {
        noClasses()
            .that()
            .resideInAPackage("$base.orders..")
            .should()
            .dependOnClassesThat(
                resideInAPackage("$base.seats..").and(not(equivalentTo(SeatService::class.java))),
            ).check(classes)
    }

    @Test
    fun `sales does not depend on other features`() {
        noClasses()
            .that()
            .resideInAPackage("$base.sales..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$base.seats..", "$base.orders..")
            .check(classes)
    }
}
