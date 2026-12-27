import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    kotlin("plugin.jpa") version "2.3.21"
    id("org.springframework.boot") version "4.1.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.jlleitschuh.gradle.ktlint") version "14.0.1"
}

group = "it.polito.wa2"
version = "0.0.1-SNAPSHOT"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-starter-amqp")
    implementation("org.springframework.retry:spring-retry:2.0.12")
    runtimeOnly("org.postgresql:postgresql")

    // Test dependencies
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.tngtech.archunit:archunit:1.5.1")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("io.mockk:mockk:1.14.12")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.addAll(
            "-Xjsr305=strict",
            "-Xannotation-default-target=param-property",
            "-Xjdk-release=21",
        )
    }
}

// Hibernate needs open entity classes for its proxies
allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

// ---- Tests: three kinds, each with its tag and its own task ----

// Common to the three tasks: JUnit 5, the classes and libraries of src/test, the log of the results
tasks.withType<Test> {
    useJUnitPlatform()
    testClassesDirs =
        sourceSets.test
            .get()
            .output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    failOnNoDiscoveredTests = false // a service may have no tests of a kind yet
    testLogging {
        events("failed", "passed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

// The default task of Gradle is replaced by the three below: its name would not say which tests run
tasks.test {
    enabled = false
}

// Static checks on the compiled classes, like the lint: build runs them
val architectureTest =
    tasks.register<Test>("architectureTest") {
        description = "Runs the architecture tests (ArchUnit)."
        group = "verification"
        useJUnitPlatform { includeTags("architecture") }
    }

tasks.check {
    dependsOn(architectureTest)
}

val unitTest =
    tasks.register<Test>("unitTest") {
        description = "Runs the unit tests: no Docker."
        group = "verification"
        useJUnitPlatform { includeTags("unit") }
        shouldRunAfter(architectureTest)
    }

val integrationTest =
    tasks.register<Test>("integrationTest") {
        description = "Runs the integration tests, on PostgreSQL with Testcontainers."
        group = "verification"
        useJUnitPlatform { includeTags("integration") }
        shouldRunAfter(unitTest)
    }
