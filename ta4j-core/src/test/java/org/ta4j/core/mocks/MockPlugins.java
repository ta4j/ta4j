/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.mocks;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Rule;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.rules.named.NamedRuleProvider;
import org.ta4j.core.serialization.TypeResolver;
import org.ta4j.core.strategy.named.NamedStrategy;
import org.ta4j.core.strategy.named.NamedStrategyProvider;

/**
 * Two versions of a plugin jar, compiled once per test JVM into their own class
 * loaders, for tests of the class-loader extension points.
 */
public final class MockPlugins {

    public static final String PACKAGE = "acme.plugin";
    public static final String STRATEGY = PACKAGE + ".PluginStrategy";
    public static final String RULE = PACKAGE + ".PluginRule";
    public static final String INDICATOR = PACKAGE + ".PluginIndicator";
    public static final String FIRST_OWNER = "v1";
    public static final String SECOND_OWNER = "v2";

    private MockPlugins() {
    }

    public static URLClassLoader firstVersion() {
        return Loaders.FIRST;
    }

    public static URLClassLoader secondVersion() {
        return Loaders.SECOND;
    }

    public static Path firstVersionClasses() {
        return Loaders.ROOT.resolve("v1/classes");
    }

    /**
     * @return a new loader over the first version's classes that nothing else
     *         references, so tests can check that it becomes unreachable
     */
    public static URLClassLoader newFirstVersionLoader() {
        try {
            return new URLClassLoader(new URL[] { firstVersionClasses().toUri().toURL() },
                    MockPlugins.class.getClassLoader());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static Path newRoot(String name) {
        return Loaders.ROOT.resolve(name);
    }

    /**
     * Removes every registration the plugin fixtures can leave behind.
     */
    public static void unregisterAll() {
        for (String owner : List.of(FIRST_OWNER, SECOND_OWNER)) {
            NamedStrategy.unregisterAll(owner);
            NamedRule.unregisterAll(owner);
            TypeResolver.unregisterAll(owner);
        }
        NamedStrategy.lookup("HiddenStrategy").ifPresent(NamedStrategy::unregisterImplementation);
    }

    public static Indicator<?> newPluginIndicator(ClassLoader loader, BarSeries series)
            throws ReflectiveOperationException {
        return (Indicator<?>) loader.loadClass(INDICATOR)
                .getConstructor(Indicator.class)
                .newInstance(new ClosePriceIndicator(series));
    }

    public static Rule newPluginRule(ClassLoader loader, BarSeries series) throws ReflectiveOperationException {
        return (Rule) loader.loadClass(RULE)
                .getConstructor(Indicator.class, Indicator.class)
                .newInstance(newPluginIndicator(loader, series), new ClosePriceIndicator(series));
    }

    private static final class Loaders {
        private static final Path ROOT;
        private static final URLClassLoader FIRST;
        private static final URLClassLoader SECOND;

        static {
            try {
                ROOT = Files.createTempDirectory("ta4j-plugins");
                FIRST = compilePlugin(ROOT.resolve("v1"));
                SECOND = compilePlugin(ROOT.resolve("v2"));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }

    private static URLClassLoader compilePlugin(Path root) throws IOException {
        Map<String, String> files = Map.of("PluginIndicator", """
                package acme.plugin;

                import org.ta4j.core.Indicator;
                import org.ta4j.core.indicators.CachedIndicator;
                import org.ta4j.core.num.Num;

                public class PluginIndicator extends CachedIndicator<Num> {
                    private final Indicator<Num> source;

                    public PluginIndicator(Indicator<Num> source) {
                        super(source);
                        this.source = source;
                    }

                    @Override
                    protected Num calculate(int index) {
                        return source.getValue(index).multipliedBy(getBarSeries().numFactory().two());
                    }

                    @Override
                    public int getCountOfUnstableBars() {
                        return 0;
                    }
                }
                """, "PluginRule", """
                package acme.plugin;

                import org.ta4j.core.Indicator;
                import org.ta4j.core.num.Num;
                import org.ta4j.core.rules.OverIndicatorRule;

                public class PluginRule extends OverIndicatorRule {
                    public PluginRule(Indicator<Num> first, Indicator<Num> second) {
                        super(first, second);
                    }
                }
                """, "PluginStrategy",
                """
                                        package acme.plugin;

                                        import org.ta4j.core.BarSeries;
                                        import org.ta4j.core.rules.BooleanRule;
                        import org.ta4j.core.rules.named.NamedRule;
                                        import org.ta4j.core.strategy.named.NamedStrategy;

                                        public class PluginStrategy extends NamedStrategy {
                                            public PluginStrategy(BarSeries series, String... parameters) {
                                                super(buildLabel(PluginStrategy.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
                                            }
                                        }
                                        """,
                "GuardedIndicator", """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.Indicator;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class GuardedIndicator extends CachedIndicator<Num> {
                            private final Indicator<Num> source;

                            public GuardedIndicator(BarSeries series) {
                                super(series);
                                throw new IllegalArgumentException("guarded");
                            }

                            GuardedIndicator(Indicator<Num> source) {
                                super(source);
                                this.source = source;
                            }

                            @Override
                            protected Num calculate(int index) {
                                return source.getValue(index);
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """, "PluginNamedRule", """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.named.NamedRule;

                        public class PluginNamedRule extends NamedRule {
                            public PluginNamedRule(BarSeries series, String... parameters) {
                                super(PluginNamedRule.class, parameters);
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """, "HiddenStrategy",
                """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.rules.BooleanRule;
                        import org.ta4j.core.strategy.named.NamedStrategy;

                        public class HiddenStrategy extends NamedStrategy {
                            HiddenStrategy(BarSeries series, String... parameters) {
                                super(buildLabel(HiddenStrategy.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
                            }
                        }
                        """,
                "Signal", """
                        package acme.plugin;

                        import org.ta4j.core.Indicator;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class Signal extends CachedIndicator<Num> {
                            private final Indicator<Num> source;

                            public Signal(Indicator<Num> source) {
                                super(source);
                                this.source = source;
                            }

                            @Override
                            protected Num calculate(int index) {
                                return source.getValue(index).plus(getBarSeries().numFactory().one());
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """, "RuleSignal", """
                        package acme.plugin;

                        import org.ta4j.core.Indicator;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class RuleSignal extends CachedIndicator<Num> {
                            private final Indicator<Num> source;

                            public RuleSignal(Indicator<Num> source) {
                                super(source);
                                this.source = source;
                            }

                            @Override
                            protected Num calculate(int index) {
                                return source.getValue(index).minus(getBarSeries().numFactory().one());
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """, "Condition", """
                        package acme.plugin;

                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.AbstractRule;
                        import org.ta4j.core.serialization.ComponentDescriptor;

                        public class Condition extends AbstractRule {
                            private Condition(ComponentDescriptor descriptor) {
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """, "PluginStrategies", """
                        package acme.plugin;

                        import java.util.Collection;
                        import java.util.List;
                        import org.ta4j.core.strategy.named.NamedStrategy;
                        import org.ta4j.core.strategy.named.NamedStrategyProvider;

                        public class PluginStrategies implements NamedStrategyProvider {
                            @Override
                            public Collection<Class<? extends NamedStrategy>> namedStrategies() {
                                return List.of(PluginStrategy.class);
                            }
                        }
                        """);
        Map<String, String> sources = new LinkedHashMap<>();
        files.forEach((name, source) -> sources.put(PACKAGE + "." + name, source));
        sources.put(PACKAGE + ".Gate", """
                package acme.plugin;

                import org.ta4j.core.BarSeries;
                import org.ta4j.core.BaseBarSeriesBuilder;
                import org.ta4j.core.Indicator;
                import org.ta4j.core.indicators.helpers.ConstantIndicator;
                import org.ta4j.core.num.Num;
                import org.ta4j.core.rules.OverIndicatorRule;

                public class Gate extends OverIndicatorRule {
                    private static final BarSeries EMPTY = new BaseBarSeriesBuilder().build();

                    public Gate() {
                        this(new ConstantIndicator<>(EMPTY, EMPTY.numFactory().zero()),
                                new ConstantIndicator<>(EMPTY, EMPTY.numFactory().one()));
                    }

                    public Gate(Indicator<Num> first, Indicator<Num> second) {
                        super(first, second);
                    }
                }
                """);
        sources.put(PACKAGE + ".Toggle", """
                package acme.plugin;

                import org.ta4j.core.BarSeries;
                import org.ta4j.core.TradingRecord;
                import org.ta4j.core.rules.named.NamedRule;

                public class Toggle extends NamedRule {
                    public Toggle() {
                        super(Toggle.class);
                    }

                    public Toggle(BarSeries series, String... parameters) {
                        super(Toggle.class, parameters);
                    }

                    @Override
                    public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                        return true;
                    }
                }
                """);
        sources.put(PACKAGE + ".PluginRules", """
                package acme.plugin;

                import java.util.Collection;
                import java.util.List;
                import org.ta4j.core.rules.named.NamedRule;
                import org.ta4j.core.rules.named.NamedRuleProvider;

                public class PluginRules implements NamedRuleProvider {
                    @Override
                    public Collection<Class<? extends NamedRule>> namedRules() {
                        return List.of(PluginNamedRule.class);
                    }
                }
                """);
        sources.put("ClosePriceIndicator", """
                import org.ta4j.core.BarSeries;
                import org.ta4j.core.indicators.CachedIndicator;
                import org.ta4j.core.num.Num;

                public class ClosePriceIndicator extends CachedIndicator<Num> {
                    public ClosePriceIndicator(BarSeries series) {
                        super(series);
                    }

                    @Override
                    protected Num calculate(int index) {
                        return getBarSeries().numFactory().zero();
                    }

                    @Override
                    public int getCountOfUnstableBars() {
                        return 0;
                    }
                }
                """);
        URLClassLoader loader = compile(root, sources, PACKAGE + ".PluginStrategies",
                MockPlugins.class.getClassLoader(), "");
        Files.writeString(root.resolve("classes/META-INF/services/" + NamedRuleProvider.class.getName()),
                PACKAGE + ".PluginRules\n");
        return loader;
    }

    /**
     * Compiles sources into a fresh loader whose service file lists
     * {@code provider}.
     */
    public static URLClassLoader compile(Path root, Map<String, String> sourcesByClass, String provider,
            ClassLoader parent, String extraClasspath) throws IOException {
        Path sources = root.resolve("src");
        Path classes = root.resolve("classes");
        Files.createDirectories(classes.resolve("META-INF/services"));
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        if (!extraClasspath.isEmpty()) {
            classpath += File.pathSeparator + extraClasspath;
        }
        List<String> arguments = new ArrayList<>(
                List.of("-d", classes.toString(), "-classpath", classpath, "-proc:none"));
        for (Map.Entry<String, String> file : sourcesByClass.entrySet()) {
            Path source = sources.resolve(file.getKey().replace('.', '/') + ".java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, file.getValue());
            arguments.add(source.toString());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler.run(null, null, null, arguments.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("Plugin fixture failed to compile");
        }
        Files.writeString(classes.resolve("META-INF/services/" + NamedStrategyProvider.class.getName()),
                provider + "\n");
        try {
            return new URLClassLoader(new URL[] { classes.toUri().toURL() }, parent);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
