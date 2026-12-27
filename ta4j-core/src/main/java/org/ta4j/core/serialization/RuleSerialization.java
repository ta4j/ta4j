/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Rule;
import org.ta4j.core.named.NamedAssetKind;
import org.ta4j.core.named.NamedAssetRegistry;
import org.ta4j.core.indicators.ATRIndicator;
import org.ta4j.core.indicators.helpers.CrossIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.rules.helper.ChainLink;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.serialization.DescriptorTrust.Origin;
import org.ta4j.core.serialization.DescriptorTrust.ResolvedType;

import java.lang.reflect.*;
import java.util.*;
import java.util.function.Predicate;

/**
 * Serializes and deserializes {@link Rule} instances into structured
 * {@link ComponentDescriptor} payloads.
 *
 * <p>
 * The implementation performs a best-effort reflection based introspection to
 * capture the constructor arguments that were used to build a rule. Only rule
 * classes that keep references to their constructor arguments (directly or via
 * nested helper classes) can be reconstructed. Rules that eagerly transform
 * their inputs into derived indicators without keeping the original constructor
 * arguments may not be fully supported.
 *
 * <p>
 * <b>Trust boundary.</b> Descriptors are untrusted by default:
 * {@link #fromDescriptor(BarSeries, ComponentDescriptor)} only constructs rules
 * that ta4j ships (types under {@code org.ta4j.core}), rejects other fully
 * qualified class names before they are loaded, and only infers public
 * constructors. Use
 * {@link #fromTrustedDescriptor(BarSeries, ComponentDescriptor)} for custom
 * rules described by data your own code controls.
 *
 * @since 0.19
 */
public final class RuleSerialization {

    private static final String RULE_PACKAGE = "org.ta4j.core.rules";
    /** Packages whose types are written and reported by simple name. */
    private static final Set<String> SIMPLE_NAME_PACKAGES = Set.of("org.ta4j.core", RULE_PACKAGE,
            "org.ta4j.core.indicators", "org.ta4j.core.num", "java.lang");
    private static final String RULE_ARRAY_PREFIX = "__ruleArray_";

    private RuleSerialization() {
    }

    /**
     * Checks if a rule supports serialization/deserialization.
     * <p>
     * This method attempts to locate a supported constructor signature for the
     * rule. If a constructor can be matched, serialization is supported. Otherwise,
     * the rule cannot be serialized and attempting to serialize it will throw a
     * {@link RuleSerializationException}.
     *
     * @param rule the rule to check
     * @return {@code true} if the rule supports serialization, {@code false}
     *         otherwise
     * @throws NullPointerException if rule is null
     */
    public static boolean isSerializationSupported(Rule rule) {
        Objects.requireNonNull(rule, "rule");
        return ConstructorMatch.locate(rule) != null;
    }

    /**
     * Simplifies class names for common types to reduce JSON size. Rules,
     * Indicators, and common java.lang types use simple names.
     *
     * @param clazz the class to simplify
     * @return simplified class name or fully qualified name if not a common type
     */
    private static String simplifyClassName(Class<?> clazz) {
        if (clazz.isPrimitive() || clazz.isArray() && clazz.getComponentType().isPrimitive()) {
            return clazz.getName();
        }
        return SIMPLE_NAME_PACKAGES.contains(clazz.getPackageName()) ? clazz.getSimpleName() : clazz.getName();
    }

    /**
     * Converts a {@link Rule} into a {@link ComponentDescriptor} hierarchy.
     *
     * @param rule rule instance
     * @return descriptor describing the rule
     * @throws RuleSerializationException if the rule does not support
     *                                    serialization. Use
     *                                    {@link #isSerializationSupported(Rule)} to
     *                                    check support before calling this method.
     * @throws NullPointerException       if rule is null
     */
    public static ComponentDescriptor describe(Rule rule) {
        Objects.requireNonNull(rule, "rule");
        return describe(rule, new IdentityHashMap<>());
    }

    /**
     * Renders a rule as a compact named shorthand expression when the default
     * registry recognizes its descriptor.
     *
     * @param rule rule instance
     * @return compact expression
     * @throws IllegalArgumentException if no shorthand binding can represent the
     *                                  rule
     * @since 0.23.1
     */
    public static String toExpression(Rule rule) {
        return toExpression(rule, NamedAssetRegistry.defaultRegistry());
    }

    /**
     * Renders a rule as a compact named shorthand expression when the supplied
     * registry recognizes its descriptor.
     *
     * @param rule     rule instance
     * @param registry named asset registry
     * @return compact expression
     * @throws IllegalArgumentException if no shorthand binding can represent the
     *                                  rule
     * @since 0.23.1
     */
    public static String toExpression(Rule rule, NamedAssetRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        ComponentDescriptor descriptor = describe(rule);
        return registry.toExpression(NamedAssetKind.RULE, descriptor)
                .orElseThrow(() -> new IllegalArgumentException(
                        "No named rule shorthand registered for descriptor: " + descriptor));
    }

    /**
     * Rebuilds a rule from a compact named shorthand expression using the default
     * registry.
     *
     * @param series     bar series to use for indicator construction
     * @param expression shorthand expression
     * @return reconstructed rule
     * @since 0.23.1
     */
    public static Rule fromExpression(BarSeries series, String expression) {
        return fromExpression(series, expression, NamedAssetRegistry.defaultRegistry());
    }

    /**
     * Rebuilds a rule from a compact named shorthand expression using the supplied
     * registry.
     *
     * @param series     bar series to use for indicator construction
     * @param expression shorthand expression
     * @param registry   named asset registry
     * @return reconstructed rule
     * @since 0.23.1
     */
    public static Rule fromExpression(BarSeries series, String expression, NamedAssetRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        ComponentDescriptor descriptor = registry.toDescriptor(NamedAssetKind.RULE, expression);
        return fromDescriptor(series, descriptor);
    }

    private static ComponentDescriptor describe(Rule rule, IdentityHashMap<Rule, ComponentDescriptor> visited) {
        ComponentDescriptor cached = visited.get(rule);
        if (cached != null) {
            return cached;
        }

        ConstructorMatch match = ConstructorMatch.locate(rule);
        if (match == null) {
            String ruleClassName = rule.getClass().getSimpleName();
            String message = String.format(
                    "Rule '%s' does not support serialization. Serialization support has not yet been implemented for this rule type. "
                            + "See the TODO comment in the %s class for implementation details. "
                            + "Use RuleSerialization.isSerializationSupported(rule) to check if a rule supports serialization before attempting to serialize it.",
                    ruleClassName, ruleClassName);
            throw new RuleSerializationException(message);
        }

        Class<?> ruleClass = rule.getClass();
        String typeName = ruleClass.getPackageName().equals("org.ta4j.core.rules") ? ruleClass.getSimpleName()
                : ruleClass.getName();
        ComponentDescriptor.Builder builder = ComponentDescriptor.builder().withType(typeName);

        Map<String, Object> parameters = new LinkedHashMap<>();
        List<ComponentDescriptor> components = new ArrayList<>();

        ArgumentContext context = new ArgumentContext(parameters, components, visited);
        for (Argument argument : match.arguments) {
            argument.serialize(context);
        }

        // Serialize components and parameters; deserialization infers constructor
        // signature from these
        if (!parameters.isEmpty()) {
            builder.withParameters(parameters);
        }
        for (ComponentDescriptor component : components) {
            builder.addComponent(component);
        }

        ComponentDescriptor descriptor = builder.build();

        boolean hasCustomName = false;
        String customName = null;
        if (rule instanceof org.ta4j.core.rules.AbstractRule abstractRule) {
            hasCustomName = abstractRule.hasCustomName();
            if (hasCustomName) {
                customName = abstractRule.getName();
            }
        } else {
            String currentName = rule.getName();
            if (currentName != null && !currentName.isBlank() && !currentName.equals(rule.getClass().getSimpleName())) {
                hasCustomName = true;
                customName = currentName;
            }
        }

        if (hasCustomName && customName != null) {
            Map<String, Object> params = new LinkedHashMap<>(descriptor.getParameters());
            params.put("__customName", customName);
            builder.withParameters(params);
            if (descriptor.getLabel() == null) {
                builder.withLabel(customName);
            }
            descriptor = builder.build();
        }

        visited.put(rule, descriptor);
        return descriptor;
    }

    /**
     * Rebuilds a rule from a descriptor tree.
     *
     * @param series     series to use for {@link Num} reconstruction and indicator
     *                   factories
     * @param descriptor descriptor describing the rule
     * @return reconstructed rule
     * @throws RuleSerializationException      if the rule type does not support
     *                                         deserialization (e.g., no matching
     *                                         constructor can be found)
     * @throws IllegalStateException           if construction fails, including an
     *                                         unavailable dependency of the
     *                                         resolved type or of a nested rule
     * @throws IndicatorSerializationException if a nested indicator cannot be
     *                                         reconstructed because one of its
     *                                         dependencies is unavailable
     * @throws NullPointerException            if series or descriptor is null
     */
    public static Rule fromDescriptor(BarSeries series, ComponentDescriptor descriptor) {
        return fromDescriptor(series, descriptor, null);
    }

    /**
     * Rebuilds any rule, including custom rules outside ta4j, from a descriptor
     * tree that the caller trusts.
     * <p>
     * Named classes are initialized and their constructors, including non-public
     * ones, are invoked for this rule and every nested rule and strategy component.
     * Only pass descriptors that your own code produced or otherwise controls; use
     * {@link #fromDescriptor(BarSeries, ComponentDescriptor)} for external input.
     *
     * @param series     series to use for {@link Num} reconstruction and indicator
     *                   factories
     * @param descriptor trusted descriptor describing the rule
     * @return reconstructed rule
     * @throws NullPointerException if series or descriptor is null
     * @since 0.30.2
     */
    public static Rule fromTrustedDescriptor(BarSeries series, ComponentDescriptor descriptor) {
        return DescriptorTrust.trusted(() -> fromDescriptor(series, descriptor, null));
    }

    /**
     * Rebuilds a rule from a descriptor tree, optionally with a parent context for
     * resolving Strategy-level components.
     *
     * @param series        series to use for {@link Num} reconstruction and
     *                      indicator factories
     * @param descriptor    descriptor describing the rule
     * @param parentContext optional parent context for resolving shared components
     * @return reconstructed rule
     * @throws RuleSerializationException      if the rule type does not support
     *                                         deserialization (e.g., no matching
     *                                         constructor can be found)
     * @throws IllegalStateException           if construction fails, including an
     *                                         unavailable dependency of the
     *                                         resolved type or of a nested rule
     * @throws IndicatorSerializationException if a nested indicator cannot be
     *                                         reconstructed because one of its
     *                                         dependencies is unavailable
     * @throws NullPointerException            if series or descriptor is null
     */
    public static Rule fromDescriptor(BarSeries series, ComponentDescriptor descriptor,
            ReconstructionContext parentContext) {
        Objects.requireNonNull(series, "series");
        Objects.requireNonNull(descriptor, "descriptor");

        String type = descriptor.getType();
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Rule descriptor missing type: " + descriptor);
        }

        return construct(series, descriptor, parentContext, resolveRuleType(type));
    }

    /**
     * Rebuilds a rule of an already resolved type, so a registration change between
     * two lookups cannot swap the class.
     */
    static Rule construct(BarSeries series, ComponentDescriptor descriptor, ReconstructionContext parentContext,
            ResolvedType<Rule> resolved) {
        Class<? extends Rule> ruleType = resolved.type();
        try {
            // Infer constructor signature from children and parameters.
            ReconstructionContext context = new ReconstructionContext(series, descriptor, parentContext);
            DeserializationMatch match = inferConstructor(resolved, descriptor, context);

            try {
                match.constructor.setAccessible(true);
            } catch (SecurityException ex) {
                // SecurityManager may prevent changing accessibility.
                // Continue without changing accessibility - if the constructor is already
                // accessible, newInstance will succeed; otherwise it will throw
                // IllegalAccessException which is caught below.
            }
            Rule rule = match.constructor.newInstance(match.arguments);

            restoreCustomName(rule, descriptor);
            return rule;
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | LinkageError ex) {
            throw new IllegalStateException("Failed to construct rule: " + ruleType.getName(), ex);
        }
    }

    static void restoreCustomName(Rule rule, ComponentDescriptor descriptor) {
        // Custom names can be stored either as:
        // 1. The label (for top-level rules)
        // 2. The "__customName" parameter (for child rules, where label is used for
        // matching)
        String customName = null;
        Map<String, Object> params = descriptor.getParameters();
        if (params.containsKey("__customName")) {
            customName = String.valueOf(params.get("__customName"));
        } else {
            String label = descriptor.getLabel();
            if (label != null && !isSimpleIdentifier(label)) {
                // Label is not a simple identifier, so it's likely a custom name
                customName = label;
            }
        }

        if (customName != null) {
            rule.setName(customName);
        }
    }

    /**
     * Resolves a descriptor rule type without initializing non-rule classes. A
     * missing class and a class that does not implement {@link Rule} produce the
     * same failure so descriptor input cannot probe the classpath.
     *
     * @param type fully qualified name or simple name in
     *             {@code org.ta4j.core.rules}
     * @return resolved rule type
     * @throws IllegalArgumentException if no matching {@link Rule} type exists
     */
    static ResolvedType<Rule> resolveRuleType(String type) {
        ResolvedType<Rule> resolved = findRuleType(type);
        if (resolved == null) {
            throw new IllegalArgumentException("Unknown rule type: " + type);
        }
        return resolved;
    }

    private static ResolvedType<Rule> findRuleType(String type) {
        Class<? extends Rule> ruleType = DescriptorTrust.resolve(type, Rule.class, RULE_PACKAGE);
        if (ruleType != null) {
            return new ResolvedType<>(ruleType, Origin.CLASS_LOOKUP);
        }
        ruleType = registeredNamedRule(type);
        if (ruleType != null) {
            return new ResolvedType<>(ruleType, Origin.NAMED_REGISTRY);
        }
        ruleType = RegisteredTypeResolvers.resolve(type, Rule.class);
        return ruleType == null ? null : new ResolvedType<>(ruleType, Origin.TYPE_RESOLVER);
    }

    /**
     * Returns the {@link NamedRule} type registered under the descriptor's name.
     * Registration is an explicit opt-in by application code, like a registered
     * {@link NamedAssetRegistry} alias, so registered named rules are restored from
     * untrusted descriptors even when they live outside ta4j or are not public.
     *
     * @param type descriptor type name, simple or fully qualified
     * @return the registered type, or {@code null} if none matches exactly
     */
    static Class<? extends Rule> registeredNamedRule(String type) {
        // Nested types describe with binary names but register under simple names,
        // and a simple name may itself contain '$', so every '$' boundary is tried.
        String candidate = type.substring(type.lastIndexOf('.') + 1);
        while (true) {
            if (!candidate.isEmpty()) {
                Class<? extends NamedRule> registered = NamedRule.lookup(candidate)
                        .filter(match -> match.getName().equals(type) || match.getSimpleName().equals(type))
                        .orElse(null);
                if (registered != null) {
                    return registered;
                }
            }
            int boundary = candidate.indexOf('$');
            if (boundary < 0) {
                return null;
            }
            candidate = candidate.substring(boundary + 1);
        }
    }

    private static boolean isRegisteredNamedRule(Class<? extends Rule> ruleType) {
        return NamedRule.lookup(ruleType.getSimpleName()).orElse(null) == ruleType;
    }

    private static final class DeserializationMatch {
        final Constructor<? extends Rule> constructor;
        final Object[] arguments;
        final Class<?>[] parameterTypes;

        DeserializationMatch(Constructor<? extends Rule> constructor, Object[] arguments, Class<?>[] parameterTypes) {
            this.constructor = constructor;
            this.arguments = arguments;
            this.parameterTypes = parameterTypes;
        }
    }

    /**
     * Infers the constructor signature from components and parameters. Matches
     * components (indicators/rules) and parameters (numbers, strings, etc.) to
     * constructor parameters.
     */
    private static DeserializationMatch inferConstructor(ResolvedType<Rule> resolved, ComponentDescriptor descriptor,
            ReconstructionContext context) {
        List<ComponentDescriptor> components = descriptor.getComponents();
        Map<String, Object> parameters = descriptor.getParameters();

        // Filter out internal metadata parameters (enum types, etc.)
        Map<String, Object> filteredParams = new LinkedHashMap<>();
        Map<String, Object> metadataParams = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            if (entry.getKey().startsWith("__")) {
                metadataParams.put(entry.getKey(), entry.getValue());
            } else {
                filteredParams.put(entry.getKey(), entry.getValue());
            }
        }
        Map<String, List<Integer>> ruleArrayComponents = extractRuleArrayComponents(components, metadataParams);
        int totalArgs = computeTotalArgumentCount(components.size(), filteredParams.size(), ruleArrayComponents);

        // Try constructors in deterministic priority order:
        // 1) highest parameter count
        // 2) most specific parameter types (Num over Number, etc.)
        // 3) stable signature ordering
        Class<? extends Rule> ruleType = resolved.type();
        Constructor<?>[] constructors = ruleType.getDeclaredConstructors();
        List<Constructor<?>> orderedConstructors = new ArrayList<>(constructors.length);
        boolean registered = resolved.origin() == Origin.NAMED_REGISTRY || isRegisteredNamedRule(ruleType);
        for (Constructor<?> constructor : constructors) {
            if (registered || DescriptorTrust.mayInvoke(constructor)) {
                orderedConstructors.add(constructor);
            }
        }
        orderedConstructors.sort((left, right) -> {
            int countComparison = Integer.compare(right.getParameterCount(), left.getParameterCount());
            if (countComparison != 0) {
                return countComparison;
            }
            int specificityComparison = Integer.compare(constructorSpecificity(right), constructorSpecificity(left));
            if (specificityComparison != 0) {
                return specificityComparison;
            }
            return left.toGenericString().compareTo(right.toGenericString());
        });

        List<DeserializationMatch> matches = new ArrayList<>();
        List<Constructor<?>> matchedConstructors = new ArrayList<>();
        for (Constructor<?> constructor : orderedConstructors) {
            Class<?>[] paramTypes = constructor.getParameterTypes();
            java.lang.reflect.Parameter[] params = constructor.getParameters();

            // Check if first parameter is BarSeries (common pattern)
            int startIndex = 0;
            if (paramTypes.length > 0 && paramTypes[0].equals(BarSeries.class)) {
                startIndex = 1;
            }

            // Try to match remaining parameters
            Map<String, List<Integer>> ruleArrayCopy = copyRuleArrayComponents(ruleArrayComponents);
            DeserializationMatch match = tryMatchConstructor(constructor, paramTypes, params, startIndex, components,
                    filteredParams, context, ruleArrayCopy, totalArgs);
            if (match != null) {
                matches.add(match);
                matchedConstructors.add(constructor);
            }
        }

        if (!matches.isEmpty()) {
            if (matches.size() > 1) {
                Constructor<?> best = matchedConstructors.get(0);
                Constructor<?> secondBest = matchedConstructors.get(1);
                if (best.getParameterCount() == secondBest.getParameterCount()
                        && constructorSpecificity(best) == constructorSpecificity(secondBest)) {
                    throw new RuleSerializationException(
                            "Ambiguous constructor inference for rule type: " + ruleType.getName() + ". Candidates: "
                                    + best.toGenericString() + " and " + secondBest.toGenericString());
                }
            }
            return matches.get(0);
        }

        String ruleClassName = ruleType.getSimpleName();
        String baseMessage = buildConstructorNotFoundMessage(ruleType, components, filteredParams, constructors);
        String message = String.format(
                "Rule '%s' does not support deserialization. %s "
                        + "See the TODO comment in the %s class for implementation details.",
                ruleClassName, baseMessage, ruleClassName);
        throw new RuleSerializationException(message);
    }

    private static int constructorSpecificity(Constructor<?> constructor) {
        int score = 0;
        for (Class<?> type : constructor.getParameterTypes()) {
            score += parameterSpecificity(type);
        }
        return score;
    }

    private static int parameterSpecificity(Class<?> type) {
        if (type.equals(BarSeries.class)) {
            return 80;
        }
        if (type.equals(ATRIndicator.class)) {
            return 100;
        }
        if (Rule.class.isAssignableFrom(type) || Indicator.class.isAssignableFrom(type)) {
            return 70;
        }
        if (Num.class.isAssignableFrom(type)) {
            return 60;
        }
        if (type.isEnum()) {
            return 50;
        }
        if (type.equals(boolean.class) || type.equals(Boolean.class)) {
            return 45;
        }
        if (type.isArray()) {
            return 40 + parameterSpecificity(type.getComponentType());
        }
        if (type.isPrimitive()) {
            return 35;
        }
        if (type.equals(String.class)) {
            return 30;
        }
        if (type.equals(Number.class)) {
            return 5;
        }
        if (Number.class.isAssignableFrom(type)) {
            return 25;
        }
        return 10;
    }

    /**
     * Builds a descriptive error message when no compatible constructor is found.
     * The message includes details about what was found (components and parameters)
     * and what constructor signatures are available.
     */
    private static String buildConstructorNotFoundMessage(Class<? extends Rule> ruleType,
            List<ComponentDescriptor> components, Map<String, Object> filteredParams, Constructor<?>[] constructors) {
        StringBuilder msg = new StringBuilder();
        msg.append("No compatible constructor found for rule type: ").append(ruleType.getName());
        msg.append("\n  Found: ").append(components.size()).append(" component(s)");
        if (!components.isEmpty()) {
            msg.append(" [");
            for (int i = 0; i < components.size(); i++) {
                if (i > 0) {
                    msg.append(", ");
                }
                ComponentDescriptor comp = components.get(i);
                String type = comp != null && comp.getType() != null ? comp.getType() : "null";
                msg.append(type);
            }
            msg.append("]");
        }
        msg.append(", ").append(filteredParams.size()).append(" parameter(s)");
        if (!filteredParams.isEmpty()) {
            msg.append(" [");
            boolean first = true;
            for (Map.Entry<String, Object> entry : filteredParams.entrySet()) {
                if (!first) {
                    msg.append(", ");
                }
                first = false;
                msg.append(entry.getKey())
                        .append(": ")
                        .append(entry.getValue() != null ? entry.getValue().getClass().getSimpleName() : "null");
            }
            msg.append("]");
        }
        msg.append("\n  Looking for a constructor that accepts: ");
        if (!components.isEmpty() || !filteredParams.isEmpty()) {
            List<String> expectedParams = new ArrayList<>();
            for (ComponentDescriptor comp : components) {
                if (comp != null && comp.getType() != null) {
                    if (comp.getType().contains("Rule")) {
                        expectedParams.add("Rule");
                    } else if (comp.getType().contains("Indicator")) {
                        expectedParams.add("Indicator<Num>");
                    } else {
                        expectedParams.add(comp.getType());
                    }
                }
            }
            for (Map.Entry<String, Object> entry : filteredParams.entrySet()) {
                Object value = entry.getValue();
                if (value != null) {
                    Class<?> valueClass = value.getClass();
                    if (Num.class.isAssignableFrom(valueClass)) {
                        expectedParams.add("Num");
                    } else if (Number.class.isAssignableFrom(valueClass) || valueClass.isPrimitive()) {
                        expectedParams.add(valueClass.getSimpleName());
                    } else if (value instanceof String) {
                        expectedParams.add("String");
                    } else {
                        expectedParams.add(valueClass.getSimpleName());
                    }
                } else {
                    expectedParams.add(entry.getKey() + " (unknown type)");
                }
            }
            msg.append(String.join(", ", expectedParams));
        } else {
            msg.append("(no arguments)");
        }
        msg.append("\n  Available constructors:");
        for (Constructor<?> constructor : constructors) {
            Class<?>[] paramTypes = constructor.getParameterTypes();
            java.lang.reflect.Parameter[] params = constructor.getParameters();
            msg.append("\n    ");
            int startIndex = 0;
            if (paramTypes.length > 0 && paramTypes[0].equals(BarSeries.class)) {
                msg.append("(BarSeries");
                startIndex = 1;
                if (paramTypes.length > 1) {
                    msg.append(", ");
                }
            } else {
                msg.append("(");
            }
            for (int i = startIndex; i < paramTypes.length; i++) {
                if (i > startIndex) {
                    msg.append(", ");
                }
                msg.append(simplifyParameterType(paramTypes[i]));
                if (i < params.length && params[i].isNamePresent()) {
                    msg.append(" ").append(params[i].getName());
                }
            }
            msg.append(")");
        }
        return msg.toString();
    }

    /**
     * Simplifies a parameter type name for error messages.
     */
    private static String simplifyParameterType(Class<?> paramType) {
        if (paramType.isArray()) {
            return simplifyParameterType(paramType.getComponentType()) + "[]";
        }
        return SIMPLE_NAME_PACKAGES.contains(paramType.getPackageName()) ? paramType.getSimpleName()
                : paramType.getName();
    }

    private static DeserializationMatch tryMatchConstructor(Constructor<?> constructor, Class<?>[] paramTypes,
            java.lang.reflect.Parameter[] params, int startIndex, List<ComponentDescriptor> components,
            Map<String, Object> parameters, ReconstructionContext context,
            Map<String, List<Integer>> ruleArrayComponents, int totalArgs) {
        int paramCount = paramTypes.length - startIndex;

        // Must match total argument count
        if (paramCount != totalArgs) {
            return null;
        }

        Object[] arguments = new Object[paramTypes.length];
        Class<?>[] argumentTypes = new Class<?>[paramTypes.length];

        // Set BarSeries if present
        if (startIndex > 0) {
            arguments[0] = context.series;
            argumentTypes[0] = BarSeries.class;
        }

        // Track which components and parameters we've used
        boolean[] componentsUsed = new boolean[components.size()];
        java.util.Set<String> paramsUsed = new java.util.HashSet<>();

        // Try to match each constructor parameter
        for (int i = startIndex; i < paramTypes.length; i++) {
            Class<?> paramType = paramTypes[i];
            java.lang.reflect.Parameter parameter = params.length > i ? params[i] : null;
            String paramName = parameterName(parameter, i);

            // Try to match from components first (indicators/rules)
            boolean matched = false;
            for (int j = 0; j < components.size(); j++) {
                if (componentsUsed[j]) {
                    continue;
                }
                ComponentDescriptor component = components.get(j);
                if (component == null) {
                    continue;
                }

                // Check if component type matches parameter type
                if (isAssignableFrom(paramType, component)) {
                    Object componentValue = resolveComponent(component, paramType, context);
                    if (componentValue != null && paramType.isInstance(componentValue)) {
                        arguments[i] = componentValue;
                        argumentTypes[i] = paramType;
                        componentsUsed[j] = true;
                        matched = true;
                        break;
                    }
                }
            }

            if (!matched && paramType.isArray() && Rule.class.isAssignableFrom(paramType.getComponentType())) {
                List<Integer> indexes = ruleArrayComponents.remove(paramName);
                if (indexes == null) {
                    return null;
                }
                Object array = Array.newInstance(paramType.getComponentType(), indexes.size());
                for (int idx = 0; idx < indexes.size(); idx++) {
                    int componentIndex = indexes.get(idx);
                    ComponentDescriptor child = components.get(componentIndex);
                    Rule childRule = resolveRuleComponent(child, context);
                    if (childRule == null || !paramType.getComponentType().isInstance(childRule)) {
                        return null;
                    }
                    Array.set(array, idx, childRule);
                    componentsUsed[componentIndex] = true;
                }
                arguments[i] = array;
                argumentTypes[i] = paramType;
                matched = true;
                continue;
            }

            if (!matched && List.class.isAssignableFrom(paramType)) {
                Class<?> elementType = getListElementType(parameter);
                if (elementType != null && Rule.class.isAssignableFrom(elementType)) {
                    List<Integer> indexes = ruleArrayComponents.remove(paramName);
                    if (indexes == null) {
                        return null;
                    }
                    List<Rule> ruleList = new ArrayList<>(indexes.size());
                    for (int componentIndex : indexes) {
                        ComponentDescriptor child = components.get(componentIndex);
                        Rule childRule = resolveRuleComponent(child, context);
                        if (childRule == null || !elementType.isInstance(childRule)) {
                            return null;
                        }
                        ruleList.add(childRule);
                        componentsUsed[componentIndex] = true;
                    }
                    arguments[i] = ruleList;
                    argumentTypes[i] = paramType;
                    matched = true;
                    continue;
                }
            }

            // If not matched from components, try parameters
            if (!matched) {
                // Try exact parameter name match first
                if (parameters.containsKey(paramName)) {
                    Object paramValue = resolveParameter(parameters.get(paramName), paramType, paramName, context);
                    if (paramValue != null) {
                        arguments[i] = paramValue;
                        argumentTypes[i] = paramType;
                        paramsUsed.add(paramName);
                        matched = true;
                    }
                } else {
                    // Try to match by type from remaining parameters
                    for (Map.Entry<String, Object> entry : parameters.entrySet()) {
                        if (paramsUsed.contains(entry.getKey())) {
                            continue;
                        }
                        Object paramValue = resolveParameter(entry.getValue(), paramType, entry.getKey(), context);
                        if (paramValue != null) {
                            arguments[i] = paramValue;
                            argumentTypes[i] = paramType;
                            paramsUsed.add(entry.getKey());
                            matched = true;
                            break;
                        }
                    }
                }
            }

            if (!matched) {
                return null; // Can't match this constructor
            }
        }

        // Verify all components and parameters were used
        for (boolean used : componentsUsed) {
            if (!used) {
                return null;
            }
        }
        if (paramsUsed.size() != parameters.size()) {
            return null;
        }
        if (!ruleArrayComponents.isEmpty()) {
            return null;
        }

        @SuppressWarnings("unchecked")
        Constructor<? extends Rule> ruleConstructor = (Constructor<? extends Rule>) constructor;
        return new DeserializationMatch(ruleConstructor, arguments, argumentTypes);
    }

    private static String parameterName(java.lang.reflect.Parameter parameter, int index) {
        if (parameter != null && parameter.isNamePresent()) {
            return parameter.getName();
        }
        return "arg" + index;
    }

    private static Rule resolveRuleComponent(ComponentDescriptor component, ReconstructionContext context) {
        try {
            if (component.getLabel() != null) {
                try {
                    return context.resolveRule(component.getLabel());
                } catch (IllegalArgumentException ignored) {
                    // Fall through to descriptor reconstruction
                }
            }
            return RuleSerialization.fromDescriptor(context.series, component, context);
        } catch (RuntimeException ex) {
            throw new RuleSerializationException("Failed to resolve rule component: " + component.getType(), ex);
        }
    }

    private static Class<?> getListElementType(java.lang.reflect.Parameter parameter) {
        if (parameter == null) {
            return null;
        }
        Type genericType = parameter.getParameterizedType();
        if (genericType instanceof ParameterizedType parameterized) {
            Type[] arguments = parameterized.getActualTypeArguments();
            if (arguments.length == 1 && arguments[0] instanceof Class<?> clazz) {
                return clazz;
            }
        }
        return null;
    }

    private static int computeTotalArgumentCount(int componentCount, int parameterCount,
            Map<String, List<Integer>> ruleArrayComponents) {
        int adjustedComponents = componentCount;
        for (List<Integer> indexes : ruleArrayComponents.values()) {
            if (indexes != null && indexes.size() > 1) {
                adjustedComponents -= indexes.size() - 1;
            }
        }
        return adjustedComponents + parameterCount;
    }

    private static Map<String, List<Integer>> extractRuleArrayComponents(List<ComponentDescriptor> components,
            Map<String, Object> metadataParams) {
        if (metadataParams.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Integer> labelIndex = new LinkedHashMap<>();
        for (int i = 0; i < components.size(); i++) {
            ComponentDescriptor component = components.get(i);
            if (component != null && component.getLabel() != null) {
                labelIndex.put(component.getLabel(), i);
            }
        }
        Map<String, List<Integer>> grouped = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : metadataParams.entrySet()) {
            if (!entry.getKey().startsWith(RULE_ARRAY_PREFIX)) {
                continue;
            }
            Object raw = entry.getValue();
            if (!(raw instanceof List<?> labels) || labels.isEmpty()) {
                continue;
            }
            String name = entry.getKey().substring(RULE_ARRAY_PREFIX.length());
            List<Integer> indexes = new ArrayList<>(labels.size());
            for (Object labelObj : labels) {
                if (!(labelObj instanceof String label)) {
                    continue;
                }
                Integer index = labelIndex.get(label);
                if (index != null) {
                    indexes.add(index);
                }
            }
            if (!indexes.isEmpty()) {
                grouped.put(name, indexes);
            }
        }
        return grouped;
    }

    private static Map<String, List<Integer>> copyRuleArrayComponents(Map<String, List<Integer>> original) {
        if (original.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Map<String, List<Integer>> copy = new LinkedHashMap<>(original.size());
        for (Map.Entry<String, List<Integer>> entry : original.entrySet()) {
            copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        return copy;
    }

    private static boolean isAssignableFrom(Class<?> paramType, ComponentDescriptor child) {
        String childType = child.getType();
        if (childType == null) {
            return false;
        }
        if (!IndicatorSerialization.isBuiltInIndicator(childType)) {
            ResolvedType<Rule> rule = findRuleType(childType);
            if (rule == null) {
                Class<? extends Indicator> indicator = RegisteredTypeResolvers.resolve(childType, Indicator.class);
                if (indicator != null) {
                    return paramType.isAssignableFrom(indicator);
                }
            } else if (rule.origin() != Origin.CLASS_LOOKUP || !DescriptorTrust.isCore(rule.type())) {
                if (paramType.isAssignableFrom(rule.type()) || rule.origin() == Origin.NAMED_REGISTRY) {
                    return paramType.isAssignableFrom(rule.type());
                }
                Class<? extends Indicator> indicator = RegisteredTypeResolvers.resolve(childType, Indicator.class);
                return indicator != null && paramType.isAssignableFrom(indicator);
            }
        }

        // Check if child is an Indicator and paramType is Indicator
        if (childType.contains("Indicator") && !childType.contains("Rule")) {
            return Indicator.class.isAssignableFrom(paramType);
        }

        // Check if child is a Rule and paramType is Rule
        if (childType.contains("Rule")) {
            return Rule.class.isAssignableFrom(paramType);
        }

        return false;
    }

    /**
     * Identifies failures that constructor matching must not mistake for a
     * descriptor mismatch. Reflective constructor calls wrap their target
     * exceptions, including unexpected failures, in serializer exceptions. Expected
     * configuration failures still permit another match.
     */
    private static boolean isUnrecoverableComponentFailure(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof LinkageError) {
                return true;
            }
            if (cause instanceof InvocationTargetException invocation) {
                Throwable target = invocation.getTargetException();
                if (!(target instanceof IllegalArgumentException) && !(target instanceof IllegalStateException)
                        && !(target instanceof RuleSerializationException)
                        && !(target instanceof IndicatorSerializationException)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object resolveComponent(ComponentDescriptor component, Class<?> paramType,
            ReconstructionContext context) {
        try {
            if (Indicator.class.isAssignableFrom(paramType)) {
                if (component.getLabel() != null) {
                    try {
                        return context.resolveIndicator(component.getLabel());
                    } catch (IllegalArgumentException ignored) {
                        // Fall through to descriptor-based reconstruction if the label was
                        // stripped during JSON round-trip or doesn't map to a named component
                    }
                }
                return IndicatorSerialization.fromDescriptor(context.series, component);
            } else if (Rule.class.isAssignableFrom(paramType)) {
                // For rule components during constructor matching, we have the component
                // descriptor directly, so we should deserialize it. The component descriptor
                // contains all its nested components (like indicators), so we can deserialize
                // it independently. Label-based lookup is only needed for cross-references
                // in Strategy contexts, not for direct component matching.
                // Pass the current context as parent so nested components can resolve:
                // 1. Components from the current rule's context (for nested rules/indicators)
                // 2. Strategy-level components via the parent chain
                return RuleSerialization.fromDescriptor(context.series, component, context);
            }
        } catch (RuleSerializationException | IndicatorSerializationException | IllegalArgumentException
                | IllegalStateException e) {
            if (isUnrecoverableComponentFailure(e)) {
                throw e;
            }
            return null; // Can't resolve, try next match
        }
        return null;
    }

    private static Object resolveParameter(Object value, Class<?> paramType, String paramName,
            ReconstructionContext context) {
        if (value == null) {
            return null;
        }

        if (paramType.equals(ChainLink[].class)) {
            try {
                return deserializeChainLinks(value, context);
            } catch (RuleSerializationException | IndicatorSerializationException | IllegalStateException e) {
                if (isUnrecoverableComponentFailure(e)) {
                    throw e;
                }
                return null;
            }
        }

        try {
            // Handle BarSeries (shouldn't happen here, but just in case)
            if (paramType.equals(BarSeries.class)) {
                return context.series;
            }

            // Handle Boolean first (before primitive check, since boolean is primitive)
            if (paramType.equals(Boolean.class) || paramType.equals(boolean.class)) {
                return context.resolveBoolean(paramName);
            }

            // Handle Num
            if (paramType.equals(Num.class)) {
                return context.resolveNum(paramName);
            }

            // Handle numbers (but not boolean, which is already handled above)
            if (Number.class.isAssignableFrom(paramType)
                    || (paramType.isPrimitive() && !paramType.equals(boolean.class))) {
                return context.resolveNumber(paramName, paramType);
            }

            // Handle String
            if (paramType.equals(String.class)) {
                return context.resolveString(paramName);
            }

            // Handle Enum. The declared constructor type is authoritative; serialized
            // __enumType_* metadata is never resolved, so descriptor input cannot load
            // classes here.
            if (paramType.isEnum()) {
                return context.resolveEnum(paramName, paramType);
            }

            // Handle arrays
            if (paramType.isArray()) {
                Class<?> componentType = paramType.getComponentType();
                if (componentType.equals(boolean.class) || componentType.equals(Boolean.class)) {
                    return context.resolveBooleanArray(paramName, paramType);
                } else if (Number.class.isAssignableFrom(componentType) || componentType.isPrimitive()) {
                    return context.resolveNumberArray(paramName, paramType);
                } else if (componentType.isEnum()) {
                    return context.resolveEnumArray(paramName, componentType);
                }
            }
        } catch (Exception e) {
            if (isUnrecoverableComponentFailure(e)) {
                throw e;
            }
            return null; // Can't resolve, try next match
        }

        return null;
    }

    private static ChainLink[] deserializeChainLinks(Object raw, ReconstructionContext context) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("Chain link parameter must be a list but was " + raw);
        }
        ChainLink[] links = new ChainLink[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            if (entry == null) {
                throw new IllegalArgumentException("Chain link entry cannot be null");
            }
            if (!(entry instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Chain link entry must be an object but was " + entry);
            }
            Object ruleValue = map.get("rule");
            if (ruleValue == null) {
                throw new IllegalArgumentException("Chain link rule cannot be null");
            }
            ComponentDescriptor ruleDescriptor = parseChainLinkRule(ruleValue);
            if (ruleDescriptor == null) {
                throw new IllegalArgumentException("Chain link rule cannot be null");
            }
            Rule linkRule = RuleSerialization.fromDescriptor(context.series, ruleDescriptor, context);
            int threshold = 0;
            Object thresholdValue = map.get("threshold");
            if (thresholdValue != null) {
                Object converted = convertNumber(thresholdValue, Integer.class);
                if (converted instanceof Number number) {
                    threshold = number.intValue();
                } else if (converted != null) {
                    threshold = Integer.parseInt(String.valueOf(converted));
                } else {
                    throw new IllegalArgumentException("Invalid chain link threshold: " + thresholdValue);
                }
            }
            links[i] = new ChainLink(linkRule, threshold);
        }
        return links;
    }

    private static ComponentDescriptor parseChainLinkRule(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof ComponentDescriptor descriptor) {
            return descriptor;
        }
        if (value instanceof String json) {
            return ComponentSerialization.parse(json);
        }
        throw new IllegalArgumentException("Unsupported chain link rule payload: " + value);
    }

    private static final class ArgumentContext {

        private final Map<String, Object> parameters;
        private final List<ComponentDescriptor> components;
        private final IdentityHashMap<Rule, ComponentDescriptor> visited;

        private ArgumentContext(Map<String, Object> parameters, List<ComponentDescriptor> components,
                IdentityHashMap<Rule, ComponentDescriptor> visited) {
            this.parameters = parameters;
            this.components = components;
            this.visited = visited;
        }
    }

    static final class ReconstructionContext {

        private final BarSeries series;
        private final ComponentDescriptor descriptor;
        private final Map<String, ComponentDescriptor> componentsByLabel;
        private final ReconstructionContext parentContext;

        ReconstructionContext(BarSeries series, ComponentDescriptor descriptor) {
            this(series, descriptor, null);
        }

        ReconstructionContext(BarSeries series, ComponentDescriptor descriptor, ReconstructionContext parentContext) {
            this.series = series;
            this.descriptor = descriptor;
            this.parentContext = parentContext;
            if (descriptor.getComponents().isEmpty()) {
                this.componentsByLabel = Collections.emptyMap();
            } else {
                Map<String, ComponentDescriptor> map = new LinkedHashMap<>();
                for (ComponentDescriptor component : descriptor.getComponents()) {
                    if (component != null && component.getLabel() != null) {
                        map.put(component.getLabel(), component);
                    }
                }
                this.componentsByLabel = map;
            }
        }

        private Rule resolveRule(String label) {
            ComponentDescriptor component = componentsByLabel.get(label);
            if (component == null) {
                // Check parent context if available (for Strategy-level components)
                if (parentContext != null) {
                    return parentContext.resolveRule(label);
                }
                throw new IllegalArgumentException("Missing rule component descriptor: " + label);
            }
            // Pass the current context as parent so nested components can resolve
            // Strategy-level components
            return RuleSerialization.fromDescriptor(series, component, this);
        }

        private Indicator<?> resolveIndicator(String label) {
            ComponentDescriptor component = componentsByLabel.get(label);
            if (component == null) {
                // Check parent context if available (for Strategy-level components)
                if (parentContext != null) {
                    return parentContext.resolveIndicator(label);
                }
                throw new IllegalArgumentException("Missing indicator component descriptor: " + label);
            }
            // For indicators, we don't need to pass context since they don't have nested
            // components
            // that need Strategy-level resolution
            return IndicatorSerialization.fromDescriptor(series, component);
        }

        private Num resolveNum(String name) {
            Object value = descriptor.getParameters().get(name);
            if (value == null) {
                throw new IllegalArgumentException("Missing numeric parameter: " + name);
            }
            return series.numFactory()
                    .numOf(JsonNumberConversions.parseFiniteJsonNumber(String.valueOf(value), name).toString());
        }

        private Object resolveNumber(String name, Class<?> targetType) {
            Object raw = descriptor.getParameters().get(name);
            if (raw == null) {
                throw new IllegalArgumentException("Missing numeric parameter: " + name);
            }
            return convertNumber(raw, targetType);
        }

        private Object resolveNumberArray(String name, Class<?> targetType) {
            Object raw = descriptor.getParameters().get(name);
            if (!(raw instanceof List<?> list)) {
                throw new IllegalArgumentException("Missing numeric array parameter: " + name);
            }
            Class<?> componentType = targetType.getComponentType();
            Object array = Array.newInstance(componentType, list.size());
            for (int i = 0; i < list.size(); i++) {
                Object element = list.get(i);
                Object converted = convertNumber(element, componentType);
                if (converted == null) {
                    throw new IllegalArgumentException(
                            "Invalid numeric array parameter '" + name + "' at index " + i + ": " + element);
                }
                Array.set(array, i, converted);
            }
            return array;
        }

        private Object resolveBooleanArray(String name, Class<?> targetType) {
            Object raw = descriptor.getParameters().get(name);
            if (!(raw instanceof List<?> list)) {
                throw new IllegalArgumentException("Missing boolean array parameter: " + name);
            }
            Class<?> componentType = targetType.getComponentType();
            Object array = Array.newInstance(componentType, list.size());
            for (int i = 0; i < list.size(); i++) {
                Object converted = convertBoolean(list.get(i));
                Array.set(array, i, converted);
            }
            return array;
        }

        private String resolveString(String name) {
            Object value = descriptor.getParameters().get(name);
            return value == null ? null : String.valueOf(value);
        }

        private Boolean resolveBoolean(String name) {
            Object value = descriptor.getParameters().get(name);
            if (value == null) {
                throw new IllegalArgumentException("Missing boolean parameter: " + name);
            }
            return (Boolean) convertBoolean(value);
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private Object resolveEnum(String name, Class<?> enumType) {
            Object raw = descriptor.getParameters().get(name);
            if (raw == null) {
                throw new IllegalArgumentException("Missing enum parameter: " + name);
            }
            return Enum.valueOf((Class) enumType, String.valueOf(raw));
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private Object resolveEnumArray(String name, Class<?> enumType) {
            Object raw = descriptor.getParameters().get(name);
            if (!(raw instanceof List<?> list)) {
                throw new IllegalArgumentException("Missing enum array parameter: " + name);
            }
            Object array = Array.newInstance(enumType, list.size());
            for (int i = 0; i < list.size(); i++) {
                Object element = list.get(i);
                Object value = element == null ? null : Enum.valueOf((Class) enumType, String.valueOf(element));
                Array.set(array, i, value);
            }
            return array;
        }
    }

    private static Object convertBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static Object convertNumber(Object value, Class<?> targetType) {
        Object converted = JsonNumberConversions.convertJsonNumber(value, targetType);
        if (converted != null || targetType.equals(Number.class) || targetType.equals(Object.class)
                || Number.class.isAssignableFrom(targetType) || targetType.isPrimitive()) {
            return converted;
        }
        throw new IllegalStateException("Unsupported numeric target type: " + targetType.getName());
    }

    private static final class ConstructorMatch {

        private final Constructor<?> constructor;
        private final List<Argument> arguments;

        private ConstructorMatch(Constructor<?> constructor, List<Argument> arguments) {
            this.constructor = constructor;
            this.arguments = arguments;
        }

        private static ConstructorMatch locate(Rule rule) {
            Constructor<?>[] constructors = rule.getClass().getDeclaredConstructors();
            List<Constructor<?>> ordered = new ArrayList<>(constructors.length);
            Collections.addAll(ordered, constructors);
            ordered.sort((left, right) -> {
                int countComparison = Integer.compare(right.getParameterCount(), left.getParameterCount());
                if (countComparison != 0) {
                    return countComparison;
                }
                int specificityComparison = Integer.compare(constructorSpecificity(right),
                        constructorSpecificity(left));
                if (specificityComparison != 0) {
                    return specificityComparison;
                }
                return left.toGenericString().compareTo(right.toGenericString());
            });

            Map<String, Object> values = FieldExtractor.extract(rule);
            for (Constructor<?> constructor : ordered) {
                Optional<List<Argument>> arguments = match(rule, constructor, values);
                if (arguments.isPresent()) {
                    return new ConstructorMatch(constructor, arguments.get());
                }
            }
            return null;
        }

        private static int constructorSpecificity(Constructor<?> constructor) {
            int score = 0;
            for (Class<?> type : constructor.getParameterTypes()) {
                score += parameterSpecificity(type);
            }
            return score;
        }

        private static int parameterSpecificity(Class<?> type) {
            if (type.equals(BarSeries.class)) {
                return 80;
            }
            if (type.equals(ATRIndicator.class)) {
                return 100;
            }
            if (Rule.class.isAssignableFrom(type) || Indicator.class.isAssignableFrom(type)) {
                return 70;
            }
            if (Num.class.isAssignableFrom(type)) {
                return 60;
            }
            if (type.isEnum()) {
                return 50;
            }
            if (type.equals(boolean.class) || type.equals(Boolean.class)) {
                return 45;
            }
            if (type.isArray()) {
                return 40 + parameterSpecificity(type.getComponentType());
            }
            if (type.isPrimitive()) {
                return 35;
            }
            if (type.equals(String.class)) {
                return 30;
            }
            if (type.equals(Number.class)) {
                return 5;
            }
            if (Number.class.isAssignableFrom(type)) {
                return 25;
            }
            return 10;
        }

        private static Optional<List<Argument>> match(Rule rule, Constructor<?> constructor,
                Map<String, Object> values) {
            Parameter[] parameters = constructor.getParameters();
            List<Argument> arguments = new ArrayList<>(parameters.length);
            Set<String> used = new LinkedHashSet<>();
            Set<String> labels = new HashSet<>();
            Map<String, Object> unnamed = unnamedComponents(rule, parameters, values);

            for (int index = 0; index < parameters.length; index++) {
                Parameter parameter = parameters[index];
                Class<?> type = parameter.getType();
                String name = parameterName(parameter, index);

                if (BarSeries.class.isAssignableFrom(type)) {
                    arguments.add(Argument.series(name, type));
                    continue;
                }

                if (Rule.class.isAssignableFrom(type)) {
                    Match match = findComponentMatch(values, unnamed, used, name,
                            value -> acceptsComponent(rule, parameter, value));
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.rule(name, type, (Rule) match.value, match.label(labels)));
                    continue;
                }

                if (Indicator.class.isAssignableFrom(type)) {
                    Match match = findComponentMatch(values, unnamed, used, name,
                            value -> acceptsComponent(rule, parameter, value));
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.indicator(name, type, (Indicator<?>) match.value, match.label(labels)));
                    continue;
                }

                if (Num.class.isAssignableFrom(type)) {
                    Match match = findMatchByName(values, used, name, Num.class::isInstance);
                    if (match == null) {
                        match = findMatch(values, used, Num.class::isInstance);
                    }
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.num(name, type, (Num) match.value));
                    continue;
                }

                if (type.isArray()) {
                    Match match = findArrayMatch(values, used, type);
                    if (match == null) {
                        return Optional.empty();
                    }
                    Class<?> componentType = type.getComponentType();
                    if (componentType.equals(boolean.class) || componentType.equals(Boolean.class)) {
                        arguments.add(Argument.boolArray(name, type, match.value));
                        continue;
                    }
                    if (componentType.isEnum()) {
                        arguments.add(Argument.enumArray(name, type, match.value));
                        continue;
                    }
                    if (Rule.class.isAssignableFrom(componentType)) {
                        arguments.add(Argument.ruleArray(name, type, (Rule[]) match.value, name));
                        continue;
                    }
                    if (isNumericType(componentType)) {
                        arguments.add(Argument.numberArray(name, type, match.value));
                        continue;
                    }
                    if (componentType.equals(ChainLink.class)) {
                        arguments.add(Argument.chainLinks(name, (ChainLink[]) match.value));
                        continue;
                    }
                    return Optional.empty();
                }

                if (type.isEnum()) {
                    Match match = findMatchByName(values, used, name, type::isInstance);
                    if (match == null) {
                        match = findMatch(values, used, type::isInstance);
                    }
                    if (match == null) {
                        return Optional.empty();
                    }
                    @SuppressWarnings("unchecked")
                    Class<? extends Enum<?>> enumType = (Class<? extends Enum<?>>) type;
                    arguments.add(Argument.enumValue(name, enumType, (Enum<?>) match.value));
                    continue;
                }

                if (type.equals(String.class)) {
                    Match match = findMatchByName(values, used, name, value -> value instanceof String);
                    if (match == null) {
                        match = findMatch(values, used, value -> value instanceof String);
                    }
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.string(name, match.value));
                    continue;
                }

                if (type.equals(boolean.class) || type.equals(Boolean.class)) {
                    Match match = findMatchByName(values, used, name, value -> value instanceof Boolean);
                    if (match == null) {
                        match = findMatch(values, used, value -> value instanceof Boolean);
                    }
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.bool(name, type, (Boolean) match.value));
                    continue;
                }

                if (Number.class.isAssignableFrom(type) || type.isPrimitive()) {
                    Match match = findNumericMatch(values, used, name);
                    if (match == null) {
                        return Optional.empty();
                    }
                    arguments.add(Argument.number(name, type, match.value));
                    continue;
                }

                return Optional.empty();
            }

            return Optional.of(arguments);
        }

        private static String parameterName(Parameter parameter, int index) {
            if (parameter.isNamePresent()) {
                return parameter.getName();
            }
            return "arg" + index;
        }

        private static boolean acceptsComponent(Rule owner, Parameter parameter, Object value) {
            if (Rule.class.isAssignableFrom(parameter.getType())) {
                return parameter.getType().isInstance(value) && value != owner;
            }
            return value instanceof Indicator<?> indicator && indicatorAccepts(parameter, indicator);
        }

        /**
         * Lists, in field order, the rules and indicators for parameters that no field
         * is named after. Fields fill parameters first by name, then in order. The
         * nested components of a field that fills one are parts of that operand and are
         * left out, so they cannot replace another operand or fill an optional one that
         * is absent. The nested components of any other field, such as a
         * {@link CrossIndicator}, stand in for it when the fields alone leave a
         * parameter open.
         */
        private static Map<String, Object> unnamedComponents(Rule rule, Parameter[] parameters,
                Map<String, Object> values) {
            Map<String, Object> fields = new LinkedHashMap<>(values);
            fields.keySet().removeIf(key -> key.contains(FieldExtractor.NESTED_KEY_SEPARATOR));
            Set<String> named = new HashSet<>();
            List<Parameter> open = new ArrayList<>();
            for (int index = 0; index < parameters.length; index++) {
                Parameter parameter = parameters[index];
                boolean component = Rule.class.isAssignableFrom(parameter.getType())
                        || Indicator.class.isAssignableFrom(parameter.getType());
                if (component && findMatchByName(fields, named, parameterName(parameter, index),
                        value -> acceptsComponent(rule, parameter, value)) == null) {
                    open.add(parameter);
                }
            }
            Set<String> operands = new HashSet<>(named);
            boolean fieldsSuffice = true;
            for (Parameter parameter : open) {
                fieldsSuffice &= findMatch(fields, operands, value -> acceptsComponent(rule, parameter, value)) != null;
            }
            if (fieldsSuffice) {
                fields.keySet().removeAll(named);
                return fields;
            }
            Map<String, Object> unnamed = new LinkedHashMap<>(values);
            unnamed.keySet().removeIf(key -> {
                int separator = key.indexOf(FieldExtractor.NESTED_KEY_SEPARATOR);
                return separator < 0 ? named.contains(key) : operands.contains(key.substring(0, separator));
            });
            return unnamed;
        }

        private static Match findComponentMatch(Map<String, Object> values, Map<String, Object> unnamed,
                Set<String> used, String name, Predicate<Object> filter) {
            Match match = findMatchByName(values, used, name, filter);
            return match != null ? match : findMatch(unnamed, used, filter);
        }

        private static boolean indicatorAccepts(Parameter parameter, Indicator<?> indicator) {
            if (!parameter.getType().isInstance(indicator)) {
                return false;
            }
            Type parameterized = parameter.getParameterizedType();
            if (parameterized instanceof ParameterizedType type) {
                Type[] arguments = type.getActualTypeArguments();
                if (arguments.length == 1) {
                    Type argument = arguments[0];
                    if (argument instanceof Class<?> clazz) {
                        Class<?> actual = IndicatorIntrospector.resolveValueType(indicator.getClass());
                        if (actual != null && !clazz.isAssignableFrom(actual)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        private static Match findNumericMatch(Map<String, Object> values, Set<String> used, String preferredKey) {
            Match preferred = findMatchByName(values, used, preferredKey,
                    value -> value instanceof Number || value instanceof Num);
            if (preferred != null) {
                return preferred;
            }
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (used.contains(entry.getKey())) {
                    continue;
                }
                Object value = entry.getValue();
                if (value instanceof Number || value instanceof Num) {
                    used.add(entry.getKey());
                    return new Match(entry.getKey(), value);
                }
            }
            return null;
        }

        private static Match findMatchByName(Map<String, Object> values, Set<String> used, String key,
                Predicate<Object> filter) {
            if (key == null || key.isBlank() || used.contains(key)) {
                return null;
            }
            Object value = values.get(key);
            if (value != null && filter.test(value)) {
                used.add(key);
                return new Match(key, value);
            }
            return null;
        }

        private static Match findMatch(Map<String, Object> values, Set<String> used, Predicate<Object> filter) {
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (used.contains(entry.getKey())) {
                    continue;
                }
                Object value = entry.getValue();
                if (value != null && filter.test(value)) {
                    used.add(entry.getKey());
                    return new Match(entry.getKey(), value);
                }
            }
            return null;
        }

        private static Match findArrayMatch(Map<String, Object> values, Set<String> used, Class<?> arrayType) {
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                if (used.contains(entry.getKey())) {
                    continue;
                }
                Object value = entry.getValue();
                if (value == null) {
                    continue;
                }
                if (arrayType.isInstance(value)) {
                    used.add(entry.getKey());
                    return new Match(entry.getKey(), copyArray(value, arrayType));
                }
                if (value instanceof Collection<?> collection) {
                    Class<?> componentType = arrayType.getComponentType();
                    if (componentType != null && !componentType.isPrimitive()) {
                        Object array = collectionToArray(collection, componentType);
                        if (array != null) {
                            used.add(entry.getKey());
                            return new Match(entry.getKey(), array);
                        }
                    }
                }
            }
            return null;
        }

        private static boolean isNumericType(Class<?> type) {
            if (type.isPrimitive()) {
                return type.equals(int.class) || type.equals(long.class) || type.equals(double.class)
                        || type.equals(float.class) || type.equals(short.class) || type.equals(byte.class);
            }
            return Number.class.isAssignableFrom(type);
        }

        private static Object copyArray(Object source, Class<?> arrayType) {
            int length = Array.getLength(source);
            Object copy = Array.newInstance(arrayType.getComponentType(), length);
            System.arraycopy(source, 0, copy, 0, length);
            return copy;
        }

        private static Object collectionToArray(Collection<?> collection, Class<?> componentType) {
            Object array = Array.newInstance(componentType, collection.size());
            int index = 0;
            for (Object element : collection) {
                if (element != null && !componentType.isInstance(element)) {
                    return null;
                }
                Array.set(array, index++, element);
            }
            return array;
        }
    }

    private record Match(String key, Object value) {
        /**
         * Returns a label no earlier component of the same rule has, because a
         * component is looked up by its label when the rule is rebuilt.
         */
        private String label(Set<String> labels) {
            String name = key.substring(key.lastIndexOf('.') + 1);
            String label = name;
            for (int suffix = 2; !labels.add(label); suffix++) {
                label = name + suffix;
            }
            return label;
        }
    }

    private enum ArgumentKind {
        SERIES, RULE, RULE_ARRAY, INDICATOR, NUM, NUMBER, INT, LONG, DOUBLE, BOOLEAN, STRING, ENUM, NUMBER_ARRAY,
        INT_ARRAY, LONG_ARRAY, DOUBLE_ARRAY, BOOLEAN_ARRAY, ENUM_ARRAY, CHAIN_LINKS
    }

    private static final class Argument {

        private final ArgumentKind kind;
        private final String name;
        private final Class<?> targetType;
        private final Object value;
        private final String label;

        private Argument(ArgumentKind kind, String name, Class<?> targetType, Object value, String label) {
            this.kind = kind;
            this.name = name;
            this.targetType = targetType;
            this.value = value;
            this.label = label;
        }

        private static Argument series(String name, Class<?> targetType) {
            return new Argument(ArgumentKind.SERIES, name, targetType, null, name);
        }

        private static Argument rule(String name, Class<?> targetType, Rule rule, String label) {
            return new Argument(ArgumentKind.RULE, name, targetType, rule, label);
        }

        private static Argument ruleArray(String name, Class<?> targetType, Rule[] rules, String label) {
            return new Argument(ArgumentKind.RULE_ARRAY, name, targetType, rules, label);
        }

        private static Argument indicator(String name, Class<?> targetType, Indicator<?> indicator, String label) {
            return new Argument(ArgumentKind.INDICATOR, name, targetType, indicator, label);
        }

        private static Argument num(String name, Class<?> targetType, Num value) {
            return new Argument(ArgumentKind.NUM, name, targetType, value, name);
        }

        private static Argument chainLinks(String name, ChainLink[] value) {
            return new Argument(ArgumentKind.CHAIN_LINKS, name, ChainLink[].class, value, name);
        }

        private static Argument enumValue(String name, Class<? extends Enum<?>> targetType, Enum<?> value) {
            return new Argument(ArgumentKind.ENUM, name, targetType, value, name);
        }

        private static Argument string(String name, Object value) {
            return new Argument(ArgumentKind.STRING, name, String.class, value, name);
        }

        private static Argument bool(String name, Class<?> targetType, Boolean value) {
            return new Argument(ArgumentKind.BOOLEAN, name, targetType, value, name);
        }

        private static Argument boolArray(String name, Class<?> targetType, Object value) {
            return new Argument(ArgumentKind.BOOLEAN_ARRAY, name, targetType, value, name);
        }

        private static Argument number(String name, Class<?> targetType, Object value) {
            ArgumentKind kind = determineNumericKind(targetType);
            return new Argument(kind, name, targetType, value, name);
        }

        private static Argument numberArray(String name, Class<?> targetType, Object value) {
            ArgumentKind kind = determineNumericArrayKind(targetType.getComponentType());
            return new Argument(kind, name, targetType, value, name);
        }

        private static Argument enumArray(String name, Class<?> targetType, Object value) {
            return new Argument(ArgumentKind.ENUM_ARRAY, name, targetType, value, name);
        }

        private static ArgumentKind determineNumericKind(Class<?> targetType) {
            if (targetType.equals(int.class) || targetType.equals(Integer.class)) {
                return ArgumentKind.INT;
            }
            if (targetType.equals(long.class) || targetType.equals(Long.class)) {
                return ArgumentKind.LONG;
            }
            if (targetType.equals(double.class) || targetType.equals(Double.class)) {
                return ArgumentKind.DOUBLE;
            }
            return ArgumentKind.NUMBER;
        }

        private static ArgumentKind determineNumericArrayKind(Class<?> componentType) {
            if (componentType.equals(int.class) || componentType.equals(Integer.class)) {
                return ArgumentKind.INT_ARRAY;
            }
            if (componentType.equals(long.class) || componentType.equals(Long.class)) {
                return ArgumentKind.LONG_ARRAY;
            }
            if (componentType.equals(double.class) || componentType.equals(Double.class)) {
                return ArgumentKind.DOUBLE_ARRAY;
            }
            return ArgumentKind.NUMBER_ARRAY;
        }

        private void serialize(ArgumentContext context) {
            // Serialize components and parameters; deserialization infers constructor
            // signature from these
            switch (kind) {
            case SERIES:
                // Series is passed implicitly, not serialized
                break;
            case RULE:
                Rule rule = (Rule) value;
                ComponentDescriptor ruleDescriptor = RuleSerialization.describe(rule, context.visited);
                context.components.add(applyLabel(ruleDescriptor, label));
                break;
            case RULE_ARRAY:
                Rule[] rules = (Rule[]) value;
                List<String> labels = new ArrayList<>(rules.length);
                for (int i = 0; i < rules.length; i++) {
                    Rule element = rules[i];
                    if (element == null) {
                        continue;
                    }
                    ComponentDescriptor descriptor = RuleSerialization.describe(element, context.visited);
                    String elementLabel = label + "Idx" + i;
                    labels.add(elementLabel);
                    context.components.add(applyLabel(descriptor, elementLabel));
                }
                context.parameters.put("__ruleArray_" + name, labels);
                break;
            case INDICATOR:
                Indicator<?> indicator = (Indicator<?>) value;
                ComponentDescriptor indicatorDescriptor = IndicatorSerialization.describe(indicator);
                // Apply label for matching during deserialization
                ComponentDescriptor labeledDescriptor = applyLabel(indicatorDescriptor, label);
                context.components.add(labeledDescriptor);
                break;
            case NUM:
                if (value instanceof Num num && (Num.isNaNOrNull(num) || !Num.isFinite(num))) {
                    throw new IllegalArgumentException("Non-finite numeric parameter cannot be serialized: " + name);
                }
                context.parameters.put(name, value == null ? null : String.valueOf(value));
                break;
            case ENUM:
                Enum<?> enumValue = (Enum<?>) value;
                context.parameters.put(name, enumValue == null ? null : enumValue.name());
                // Store enum type in parameter name with special prefix for deserialization
                context.parameters.put("__enumType_" + name, simplifyClassName(targetType));
                break;
            case STRING:
                context.parameters.put(name, value);
                break;
            case BOOLEAN:
                context.parameters.put(name, value);
                break;
            case BOOLEAN_ARRAY:
                context.parameters.put(name, serializeBooleanArray(value));
                break;
            case NUMBER:
            case INT:
            case LONG:
            case DOUBLE:
                context.parameters.put(name, serializeNumber(value));
                break;
            case NUMBER_ARRAY:
            case INT_ARRAY:
            case LONG_ARRAY:
            case DOUBLE_ARRAY:
                context.parameters.put(name, serializeNumberArray(value));
                break;
            case ENUM_ARRAY:
                // Value is an array, not a List
                List<String> serialized = serializeEnumArray(value);
                context.parameters.put(name, serialized);
                // Store enum type in parameter name with special prefix for deserialization
                Class<?> componentType = targetType.getComponentType();
                if (componentType != null) {
                    context.parameters.put("__enumType_" + name, simplifyClassName(componentType));
                }
                break;
            case CHAIN_LINKS:
                context.parameters.put(name, serializeChainLinks((ChainLink[]) value, context));
                break;
            default:
                throw new IllegalStateException("Unsupported argument kind: " + kind);
            }
        }

        private static Object serializeNumber(Object value) {
            if (value instanceof Num num) {
                return String.valueOf(num);
            }
            return value;
        }

        private static List<Object> serializeNumberArray(Object array) {
            int length = Array.getLength(array);
            List<Object> serialized = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                Object element = Array.get(array, i);
                serialized.add(serializeNumber(element));
            }
            return serialized;
        }

        private static List<Object> serializeBooleanArray(Object array) {
            int length = Array.getLength(array);
            List<Object> serialized = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                serialized.add(Array.get(array, i));
            }
            return serialized;
        }

        private static List<String> serializeEnumArray(Object array) {
            int length = Array.getLength(array);
            List<String> serialized = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                Object element = Array.get(array, i);
                if (element == null) {
                    serialized.add(null);
                } else {
                    Enum<?> enumValue = (Enum<?>) element;
                    serialized.add(enumValue.name());
                }
            }
            return serialized;
        }

        private static List<Map<String, Object>> serializeChainLinks(ChainLink[] links, ArgumentContext context) {
            List<Map<String, Object>> serialized = new ArrayList<>(links.length);
            for (ChainLink link : links) {
                if (link == null) {
                    throw new IllegalArgumentException("Chain link entry cannot be null");
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("threshold", serializeNumber(link.getThreshold()));
                Rule linkRule = Objects.requireNonNull(link.getRule(), "chain link rule cannot be null");
                ComponentDescriptor descriptor = RuleSerialization.describe(linkRule, context.visited);
                payload.put("rule", ComponentSerialization.toJson(descriptor));
                serialized.add(payload);
            }
            return serialized;
        }
    }

    private static ComponentDescriptor applyLabel(ComponentDescriptor descriptor, String label) {
        if (descriptor == null) {
            return null;
        }
        ComponentDescriptor.Builder builder = ComponentDescriptor.builder()
                .withType(descriptor.getType())
                .withLabel(label);
        if (!descriptor.getParameters().isEmpty()) {
            builder.withParameters(descriptor.getParameters());
        }
        for (ComponentDescriptor component : descriptor.getComponents()) {
            builder.addComponent(component);
        }
        ComponentDescriptor result = builder.build();

        // Preserve __customName if it exists in the original descriptor
        // (it was set by describe() when the rule had a custom name)
        Object customName = descriptor.getParameters().get("__customName");
        if (customName != null) {
            Map<String, Object> params = new LinkedHashMap<>(result.getParameters());
            params.put("__customName", customName);
            builder.withParameters(params);
            result = builder.build();
        }

        return result;
    }

    /**
     * Checks if a string is a simple identifier (like "rule1", "entry", "exit")
     * used for parameter matching, as opposed to a custom name.
     */
    private static boolean isSimpleIdentifier(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        // Simple identifiers are typically: start with letter, followed by
        // letters/digits
        // and don't contain special characters like '{', '[', etc. that appear in JSON
        return str.matches("^[a-zA-Z][a-zA-Z0-9]*$");
    }

    /**
     * Compares two ComponentDescriptor objects for equality, ignoring the label
     * field. Used to determine if a rule's name matches the default name.
     */
    private static boolean descriptorsEqualIgnoringLabel(ComponentDescriptor d1, ComponentDescriptor d2) {
        if (d1 == d2) {
            return true;
        }
        if (d1 == null || d2 == null) {
            return false;
        }
        // Compare type
        if (!Objects.equals(d1.getType(), d2.getType())) {
            return false;
        }
        // Compare parameters (ignoring __customName which we add)
        Map<String, Object> params1 = new LinkedHashMap<>(d1.getParameters());
        params1.remove("__customName");
        Map<String, Object> params2 = new LinkedHashMap<>(d2.getParameters());
        params2.remove("__customName");
        if (!Objects.equals(params1, params2)) {
            return false;
        }
        // Compare components (recursively, ignoring labels)
        List<ComponentDescriptor> comps1 = d1.getComponents();
        List<ComponentDescriptor> comps2 = d2.getComponents();
        if (comps1.size() != comps2.size()) {
            return false;
        }
        for (int i = 0; i < comps1.size(); i++) {
            if (!descriptorsEqualIgnoringLabel(comps1.get(i), comps2.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static final class FieldExtractor {

        private static final String NESTED_KEY_SEPARATOR = ".";

        private static Map<String, Object> extract(Rule rule) {
            Map<String, Object> values = new LinkedHashMap<>();
            Class<?> type = rule.getClass();
            while (type != null && !type.equals(Object.class)) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())
                            || field.isSynthetic()) {
                        continue;
                    }
                    Class<?> declaringClass = field.getDeclaringClass();
                    if (declaringClass.equals(Rule.class) || Modifier.isAbstract(declaringClass.getModifiers())) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value;
                    try {
                        value = field.get(rule);
                    } catch (IllegalAccessException ex) {
                        continue;
                    }
                    if (value == null) {
                        continue;
                    }
                    if (shouldIgnore(field.getName())) {
                        continue;
                    }
                    String key = field.getName();
                    values.put(key, value);
                    // Extract nested components from composite indicators/rules
                    // Some rules store composite indicators (like CrossIndicator) as fields,
                    // but their constructors take the individual components. We need to extract
                    // these nested components via getter methods to match constructor signatures.
                    extractNestedComponents(value, key, values);
                }
                type = type.getSuperclass();
            }
            return values;
        }

        /**
         * Extracts nested components from composite indicators or rules using
         * reflection.
         *
         * <p>
         * Some rules store composite indicators (like {@link CrossIndicator}) as
         * fields, but their constructors take the individual components as separate
         * parameters. For example, {@link CrossedUpIndicatorRule} stores a
         * {@code CrossIndicator} field, but its constructor takes two separate
         * {@code Indicator<Num>} parameters.
         *
         * <p>
         * This method uses reflection to find getter methods that return
         * {@link Indicator} or {@link Rule} types, and extracts those nested components
         * so they can be matched against constructor parameters during deserialization.
         *
         * @param value    the field value (may be a composite indicator or rule)
         * @param fieldKey the field name to use as a prefix for nested component keys
         * @param values   the map to add extracted components to
         */
        private static void extractNestedComponents(Object value, String fieldKey, Map<String, Object> values) {
            if (value == null) {
                return;
            }

            Class<?> valueClass = value.getClass();
            Method[] methods = valueClass.getMethods();

            // Sort methods by name to ensure consistent ordering
            Arrays.sort(methods, Comparator.comparing(Method::getName));

            for (Method method : methods) {
                // Look for getter methods (no parameters, return type is Indicator or Rule)
                if (method.getParameterCount() != 0) {
                    continue;
                }

                String methodName = method.getName();
                // Skip if not a getter (doesn't start with "get" or has wrong return type)
                if (!methodName.startsWith("get") || methodName.length() <= 3) {
                    continue;
                }

                Class<?> returnType = method.getReturnType();
                // Check if return type is Indicator or Rule (or assignable from them)
                boolean isIndicator = Indicator.class.isAssignableFrom(returnType);
                boolean isRule = Rule.class.isAssignableFrom(returnType);

                if (!isIndicator && !isRule) {
                    continue;
                }

                // Skip if this is just the field's own getter (would cause infinite recursion)
                // We're looking for getters that return nested components, not the field itself
                if (methodName.equals("getClass") || methodName.equals("getBarSeries")) {
                    continue;
                }

                try {
                    Object nestedValue = method.invoke(value);
                    if (nestedValue != null) {
                        // Use method name (without "get" prefix, lowercased) as suffix
                        String suffix = methodName.substring(3); // Remove "get" prefix
                        String nestedKey = fieldKey + NESTED_KEY_SEPARATOR + Character.toLowerCase(suffix.charAt(0))
                                + suffix.substring(1);
                        values.put(nestedKey, nestedValue);
                    }
                } catch (IllegalAccessException | InvocationTargetException ex) {
                    // Skip methods that can't be invoked
                    continue;
                }
            }
        }

        private static boolean shouldIgnore(String name) {
            // Ignore constants (all uppercase field names)
            return name.equals(name.toUpperCase());
        }
    }

    private static final class IndicatorIntrospector {

        private static Class<?> resolveValueType(Class<?> indicatorType) {
            for (Class<?> current = indicatorType; current != null
                    && !current.equals(Object.class); current = current.getSuperclass()) {
                Type generic = current.getGenericSuperclass();
                if (generic instanceof ParameterizedType parameterized) {
                    Type raw = parameterized.getRawType();
                    if (raw instanceof Class<?> rawClass && Indicator.class.isAssignableFrom(rawClass)) {
                        Type[] arguments = parameterized.getActualTypeArguments();
                        if (arguments.length == 1 && arguments[0] instanceof Class<?> valueType) {
                            return valueType;
                        }
                    }
                }
            }
            return null;
        }
    }
}
