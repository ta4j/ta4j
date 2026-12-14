## Unreleased

### Added

- **Strategy plugins from other class loaders (#1799)**: register named strategies and rules with an owner token through `registerImplementation(owner, type)` and remove a whole plugin with `unregisterAll(owner)`, so its class loader can unload. A newer owner may shadow an older one's simple name, so two plugin versions coexist while one drains; built-in and unowned names cannot be shadowed. `NamedStrategyProvider` lets a jar list its strategies for `NamedStrategy.registerProviders(owner, loader)` without a package scan. `TypeResolver.register(owner, TypeResolver.definedBy(loader))` lets indicator, rule and strategy serialization round-trip plugin types, which serialize by binary name; supertype checks and one-message failures still apply. Apps that use none of these hooks see no change.
