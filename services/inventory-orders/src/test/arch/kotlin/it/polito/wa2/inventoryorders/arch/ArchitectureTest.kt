package it.polito.wa2.inventoryorders.arch

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test

class ArchitectureTest {

    private val basePackage = "it.polito.wa2.inventoryorders"
    private val importedClasses = ClassFileImporter().importPackages(basePackage)

    @Test
    fun `handlers should not depend on stores`() {
        noClasses()
            .that().resideInAPackage("..handler..")
            .should().dependOnClassesThat().resideInAPackage("..store..")
            .check(importedClasses)
    }

    @Test
    fun `services should not depend on handlers or stores`() {
        noClasses()
            .that().resideInAPackage("..service..")
            .should().dependOnClassesThat().resideInAnyPackage("..handler..", "..store..")
            .check(importedClasses)
    }

    @Test
    fun `domain should not depend on any outer layers`() {
        noClasses()
            .that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAnyPackage("..service..", "..handler..", "..store..")
            .check(importedClasses)
    }
}
