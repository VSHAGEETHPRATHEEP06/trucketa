package io.github.vshageethpratheep06.trucketa.tracking;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Tracking rules stay plain Java, so they can be tested and replayed without Kafka or Spring. */
@AnalyzeClasses(packages = "io.github.vshageethpratheep06.trucketa.tracking",
        importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainHasNoFrameworkDependencies = noClasses()
            .that().resideInAPackage("..tracking.domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.apache.kafka..", "org.springframework..", "io.confluent..");

    @ArchTest
    static final ArchRule topologyDoesNotDependOnSpring = noClasses()
            .that().resideInAPackage("..tracking.topology..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework..");
}
