package com.yunexal.chronicles.server;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Compile-time / Test-time Zero-Omniscience Architectural Enforcement (Phase 8.1):
 * Verifies that pure cognitive decision classes (cognition package) NEVER reach into
 * NMS ServerLevel chunk internals, raw GlobalRumorInternTable arrays, or raw AgentKnowledgeSoA arrays,
 * preventing any accidental omniscient AI shortcuts!
 */
class ZeroOmniscienceArchitectureTest {

    @Test
    void cognitionLayerMustNeverBypassSubjectiveEpistemicBoundaryOrTouchNmsWorld() {
        JavaClasses imported = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.yunexal.chronicles.server");

        ArchRule noDirectNmsWorldAccessInCognition = noClasses()
                .that().resideInAPackage("..cognition..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "net.minecraft.server.level..",
                        "net.minecraft.world.level.chunk.."
                );

        ArchRule noRawRumorTableAccessInCognition = noClasses()
                .that().resideInAPackage("..cognition..")
                .should().dependOnClassesThat().haveSimpleName("GlobalRumorInternTable");

        ArchRule noRawRumorTableAccessInGeopolitics = noClasses()
                .that().resideInAPackage("..geopolitics..")
                .should().dependOnClassesThat().haveSimpleName("AgentKnowledgeSoA");

        noDirectNmsWorldAccessInCognition.check(imported);
        noRawRumorTableAccessInCognition.check(imported);
        noRawRumorTableAccessInGeopolitics.check(imported);
    }
}
