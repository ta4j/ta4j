/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.rules.BooleanRule;

class TypeResolverTest {

    @AfterEach
    void unregisterPlugins() {
        MockPlugins.unregisterAll();
    }

    @Test
    void resolversNeverSeeSimpleOrTa4jNames() throws Exception {
        Class<?> pluginIndicator = MockPlugins.firstVersion().loadClass(MockPlugins.INDICATOR);
        TypeResolver.register(MockPlugins.FIRST_OWNER, name -> Optional.of(pluginIndicator));

        assertNull(ComponentDescriptor.builder().withType("NamedStrategy").build().getTypeClass());
        assertNull(RegisteredTypeResolvers.resolve("org.ta4j.core.Missing", Object.class));
        assertSame(pluginIndicator, RegisteredTypeResolvers.resolve("com.acme.Anything", Object.class));
    }

    @Test
    void definedByIgnoresClassesFromParentLoaders() {
        TypeResolver resolver = TypeResolver.definedBy(MockPlugins.firstVersion());

        assertTrue(resolver.resolve(MockPlugins.RULE).isPresent());
        assertEquals(Optional.empty(), resolver.resolve(BooleanRule.class.getName()));
        assertEquals(Optional.empty(), resolver.resolve(MockPlugins.PACKAGE + ".Missing"));
        assertNotSame(resolver.resolve(MockPlugins.RULE).orElseThrow(),
                TypeResolver.definedBy(MockPlugins.secondVersion()).resolve(MockPlugins.RULE).orElseThrow());
    }

    @Test
    void newestResolverWinsAndUnregisterAllRestoresTheOlder() throws Exception {
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(MockPlugins.secondVersion()));

        assertSame(MockPlugins.secondVersion().loadClass(MockPlugins.RULE),
                RuleSerialization.resolveRuleType(MockPlugins.RULE));
        assertEquals(1, TypeResolver.unregisterAll(MockPlugins.SECOND_OWNER));
        assertSame(MockPlugins.firstVersion().loadClass(MockPlugins.RULE),
                RuleSerialization.resolveRuleType(MockPlugins.RULE));
        assertEquals(1, TypeResolver.unregisterAll(MockPlugins.FIRST_OWNER));
        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.resolveRuleType(MockPlugins.RULE));
    }

    @Test
    void resolvedTypesKeepTheExpectedSupertypeCheck() {
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        String missing = MockPlugins.PACKAGE + ".Missing";

        IllegalArgumentException wrongKind = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.resolveRuleType(MockPlugins.INDICATOR));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.resolveRuleType(missing));
        assertEquals(wrongKind.getMessage().replace(MockPlugins.INDICATOR, "?"),
                unknown.getMessage().replace(missing, "?"));
    }
}
