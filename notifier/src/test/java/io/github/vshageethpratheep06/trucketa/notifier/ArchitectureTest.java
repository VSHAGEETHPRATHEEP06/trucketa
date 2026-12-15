package io.github.vshageethpratheep06.trucketa.notifier;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** The topology only connects the notifier's rules (plain Java, in notification-model) to Kafka. */
@AnalyzeClasses(packages = "io.github.vshageethpratheep06.trucketa.notifier",
        importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule topologyDoesNotDependOnSpring = noClasses()
            .that().resideInAPackage("..notifier.topology..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework..");
}
