## Unreleased


### Added

- **Rules that explain their decisions**: implement `EvaluatedRule<R>` to return an immutable typed observation from `evaluate(index, tradingRecord)` and derive its boolean with `toBoolean(result)`. Extend `AbstractEvaluatedRule<R>` for normal decision tracing. Use `and(other, joiner)` or `or(other, joiner)` to combine same-type or different-type observations into `JoinedResult<T>` with a caller-defined payload and captured logical decision. These typed joins evaluate both operands; ordinary one-argument AND/OR still short-circuit. `EvaluatedRuleExample` uses a joined confidence/exposure entry in a strategy and shows fresh rich-result inspection. Callback-backed joins do not support serialization.

### Changed

- **Pull request correctness watch**: GitHub PR activity can start fresh Codex reviews with durable per-PR coverage and scoped corrective actions. Maintainers can preview the workflow before activating it.

### Breaking

- **Untrusted analysis-criterion JSON only restores ta4j criteria (`CF-756`)**: `AnalysisCriterion.fromJson(...)`, `AnalysisCriterionSerialization.fromJson(...)` and `fromDescriptor(...)` now reject fully qualified class names outside the `org.ta4j.core.criteria` package tree before the class is loaded, initialized or constructed. Shorthand expressions still build any criterion type produced by an alias registered in the supplied `NamedAssetRegistry`. To restore custom criteria from data you control, call the new `AnalysisCriterionSerialization.fromTrustedJson(...)` or `fromTrustedDescriptor(...)`.
- **Resource limits on descriptor-reachable parameters (`CF-756`)**: settings that previously allowed unbounded CPU or memory now fail fast with `IllegalArgumentException`. LPPL profiles accept at most 100,000 grid points, 10,000 optimizer evaluations and 100,000,000 model evaluations per fit; `RWIHighIndicator` and `RWILowIndicator` accept `barCount` up to 1,000; Monte Carlo forecasts accept at most 10,000 horizon bars, 1,000,000 paths and 1,000,000,000 path steps; `OnlineChangePointForecastStateIndicator` accepts `maximumRunLength` up to 10,000; and trend-line indicators accept at most 512 swing points and 130,816 candidate pairs. Defaults are unchanged and stay well inside every limit.
- **Untrusted rule and strategy JSON only restores ta4j types (`CF-756`)**: `RuleSerialization.fromDescriptor(...)`, `StrategySerialization.fromJson(...)` and `fromDescriptor(...)` now reject fully qualified class names outside `org.ta4j.core` before the class is loaded, and only call public constructors of public classes. Rules and strategies nested inside v2 strategy JSON follow the same rule. Rule types registered with `NamedRule.registerImplementation(...)` or the named-rule package scan are still restored, including nested types serialized under their binary names, because registration is an explicit opt-in. To restore custom rules or strategies from data you control, call the new `RuleSerialization.fromTrustedDescriptor(...)`, `StrategySerialization.fromTrustedJson(...)` or `fromTrustedDescriptor(...)`.
- **More resource limits (`CF-756`)**: exact (`precision = 0`) `DecimalNum.pow(...)` returns `NaN` instead of computing results above 100,000 digits and evaluates negative exponents at the default precision; `SGMAIndicator` accepts `barCount` up to 10,001 and polynomial order up to 32; candle threshold baselines accept an average period up to 1,000; `CorrentropyKalmanFilterIndicator` accepts at most 1,000 iterations; chart images and display panels in `ta4j-examples` are limited to 16,384 pixels per side and 50,000,000 pixels in total.
- **Retrying detectors and indicators give up on a series that never settles (`CF-756`)**: When the series changes during every evaluation, `AdaptiveZigZagSwingDetector` and `ProminenceSwingDetector` throw `ConcurrentModificationException` after 8 attempts, and cached indicators with internal retries (CUSUM, EWMA variance, EMA family) return `NaN` after 1,000 attempts (EWMA return forecast: an unstable state). That value is not cached, so the next read recomputes. Custom indicators bound their own retry loops with `CachedIndicator.seriesChangeRetriesExhausted(int)`. Recent-swing indicators backed by a detector (`RecentSwingIndicators.fromDetector`) do not throw: while the detector gives up they return a `NaN` that no cache keeps, and recover on a later read once the series settles.
- **`TriggeredRule` windows no longer extend while the trigger holds (`CF-756`)**: a stage's activation window counts from the bar that armed it, and an expired stage re-arms only after its trigger has been unsatisfied for at least one bar.
- **Walk-forward tuning excludes candidates with any failed fold (`CF-756`)**: `WalkForwardTuner` counts such candidates in `failedCount` instead of ranking them on the folds that survived.

### Fixed

- **Correctness watch recovers missed merges**: Weekly reconciliation now finds pull requests merged after the watch rollout whose events were all missed, and reviews them. Discovery pages through closed items from a durable watermark on the state branch, so busy weeks cannot hide a merge. Earlier history, closed-unmerged pull requests and the watch's own corrective pull requests stay excluded.
- **Release badge and changelog ownership**: The README badge follows the latest published GitHub release rather than a prepared candidate. Release preparation moves pending changes into the canonical `release/<version>.md` GitHub release body. Historical changes are archived by version; `CHANGELOG.md` remains the pending change list. The artifact manifest now requires the standard JARs for every declared reactor module rather than relying on a hardcoded module list.
- **Threshold percentage changes no longer rescan history for every bar (`CF-756`)**: `PercentageChangeIndicator` with a notification threshold and `DifferencePercentageIndicator` reuse the previous replay once it rejoins, so a full pass reads each source bar about once instead of quadratically often. Results are unchanged.
- **MEDIUM security findings (`CF-756`)**:
  - Exact `DecimalNum` hashing, CUSUM, EWMA variance, process capability and position sizing no longer expand `BigDecimal` values without bound.
  - Strategy JSON version detection no longer misreads escaped keys, and indicator descriptors keep extreme numbers in scientific notation instead of expanding them.
  - `KinematicKalmanPriceForecastIndicator` rejects state sources that are not kinematic.
  - Swing result consistency errors report the first mismatch instead of printing both pivot chains.
  - NaN Elliott confidence scores no longer pass the minimum confidence or sort ahead of valid scenarios.
  - LPPL residuals that are only rounding noise normalize to 0 instead of saturating at ±1.
  - `DurationBarAggregator` rejects non-positive periods when it is constructed instead of only when it aggregates.
  - `TimeBarBuilder` jumps over trade gaps in one step instead of iterating once per skipped period.
  - Tick, volume and amount bar builder factories no longer keep every series they have served reachable.
  - Backtest result and sizing snapshots keep custom `Strategy` implementations instead of rebuilding them as `BaseStrategy`.
  - `CrossedDownIndicatorRule` keeps its operand order when serialized and restored.
  - `BaseBarSeries.getSubSeries(...)` and `ConcurrentBarSeries.getSubSeries(...)` no longer overflow for series ending at `Integer.MAX_VALUE`.
  - The Maven Wrapper verifies the Maven distribution checksum, the Elliott Wave snapshot workflow validates its instrument input, and the quiet build script stops at `QUIET_BUILD_MAX_SECONDS` even while output keeps progressing.
- **Lower memory and CPU on long histories (`CF-756`)**: detector-backed recent-swing pairs no longer cache a full pivot list for every scanned bar, `MutualInformationIndicator` stores only occupied bins instead of a `binCount²` matrix, RWI indicators share one true-range source across their ATR helpers, and `ElliottScenarioGenerator` is linear rather than quadratic in the number of swings with unchanged results.
