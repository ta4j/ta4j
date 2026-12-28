# ta4j-core

`ta4j-core` contains the production API surface for strategy modeling, backtesting, analysis, and live-style record management.

## Start here

- Series model: `BarSeries`, `BaseBarSeries`, `ConcurrentBarSeries`
- Strategy model: `Indicator`, `Rule`, `Strategy`
- Execution model: `BarSeriesManager`, `BacktestExecutor`, `TradeExecutionModel`
- Trade/fill model: `TradingRecord`, `BaseTradingRecord`, `Trade`, `TradeFill`
- Analysis model: `AnalysisCriterion` and criteria packages

## Choose the right execution path

- Single strategy over one series: use `BarSeriesManager`
- Many candidates, tuning, weighted ranking: use `BacktestExecutor`
- Broker-confirmed/partial-fill replay: use manual evaluation loop + `BaseTradingRecord.operate(fill)`

## Live evaluation semantics (important)

- ta4j evaluates the bar state you provide at the requested index; it does not force closed-candle-only evaluation.
- If your feed uses `addBar(bar, true)` or equivalent replace-last-bar updates, you are evaluating a live (still-forming) candle.
- If you evaluate only after adding a completed bar, you are evaluating closed candles.
- For live execution, call `shouldEnter(index, tradingRecord)` / `shouldExit(index, tradingRecord)` and keep `tradingRecord` synchronized with broker-confirmed fills.
- Add an integration guard (for example, one entry per bar index) to avoid duplicate orders when a live candle keeps the same rule state across multiple updates.

## Backtesting a live series

- `BarSeriesManager` and `BacktestExecutor` run on the series you pass, keeping its begin index; they never copy it.
- A run never trades or prices positions after its window. A signal on the last bar that needs a later bar to fill (for example next-open execution at the end of a walk-forward fold) does not fill, and a position still open at the window end is marked at the last window close or ignored, per the criterion's open-position handling. Walk-forward folds instead always end flat: a position open at a fold's last bar is exited at its close and pays the transaction cost, so fold records can be chained. To end other runs flat the same way, wrap the execution model: `new ExitOnRunEndModel(new TradeOnNextOpenModel())`.
- A position entered before the analysed window (for example on a rolling series that evicted its entry) is valued at the window's first close by mark-to-market curves, so the window's results cover only what happened inside it.
- A backtest captures the series window when it starts and runs every strategy over exactly that window. It holds no series lock while strategies run, so a live `ConcurrentBarSeries` keeps accepting writes, and bars appended meanwhile are ignored.
- `BacktestExecutor` and walk-forward runs throw `IllegalStateException` if bars inside the window are replaced, updated in place (including a forming last bar), or evicted by retention before they finish, rather than return results computed from mixed bar revisions. A rolling series with a maximum bar count evicts on every append.
- Strategies should decide from values at the evaluated index. Whole-series properties such as `getBarCount()` or `Indicator.isStable()` depend on bars after that index and see bars appended during a backtest.
- For live data, pause writes during the backtest, or build the strategies on a stable copy, for example `series.getSubSeries(series.getBeginIndex(), series.getEndIndex())`, which also leaves out the forming bar.
- `BarSeries.withReadLock(...)` is for short, bar-only reads. Do not evaluate indicators or strategies inside it: indicator caches take their own locks and then read bars, so that order can deadlock with other readers once a writer is waiting.

## Schaff Trend Cycle on a moving series

Create `SchaffTrendCycleIndicator` once and read it after each appended bar.
With enough retained bars for the cycle and warm-up, its MACD, stochastic carry
and smoothing chain continue across head advances: live and retained values
match an identically fed unbounded instance. At fixed periods, steady append/read
work does not grow with `maximumBarCount`.

A fresh instance on an already-pruned series seeds from the available history;
it cannot recover evicted observations. A source that explicitly resets after a
head advance also resets the composition. Standalone `StochasticIndicator`
keeps its existing retained-window reset behavior.

## Choose a return representation

`new PercentageChangeIndicator(close)` reports percentage points. Pass
`ReturnRepresentation.DECIMAL`, `MULTIPLICATIVE`, or `LOG` to select a decimal
return, growth factor, or natural log return instead. For a move from 100 to
110, these outputs are `10`, `0.10`, `1.10`, and `ln(1.10)`, respectively.
Logarithmic returns use bounded working precision when an unlimited decimal
context permits rounding.
Threshold-based constructors still take percentage points regardless of the
output format. Non-finite inputs or returns that the configured arithmetic
cannot represent yield `NaN`, including a growth factor that underflows to
zero. Neither non-finite prices nor unrepresentable threshold comparisons
replace the baseline. `PercentRankIndicator` still reports a rank from 0 to 100.

`PeriodicalGrowthRateIndicator` counts complete periods in bars, independently
of the series' numeric precision. Incomplete trailing periods, non-finite
prices, and unsupported rounding operations yield `NaN`.
When more bars complete a period, rereading its earlier values reflects
the completed period.
`getTotalReturn()` excludes incomplete trailing periods. It returns `NaN`
with fewer than two complete periods, or if a complete period is undefined
or the aggregate underflows or overflows.
An actual zero growth factor remains zero.

## Trace rule decisions

- To answer "why did this fire?" or "why did this not fire?", enable SLF4J `TRACE` on the relevant `Rule` or `Strategy` logger and run the normal `isSatisfied(...)`, `shouldEnter(...)`, or `shouldExit(...)` call.
- TRACE logging is the off switch; there is no mutable trace mode to set on shared rule or strategy instances.
- Default trace output is `Rule.TraceMode.VERBOSE`, which emits the evaluated rule plus child-rule path/depth fields where a composite rule evaluates children.
- Use `Rule#isSatisfiedWithTraceMode(..., Rule.TraceMode.SUMMARY)` or `Strategy#shouldEnterWithTraceMode(...)` / `shouldExitWithTraceMode(...)` for a one-shot parent summary when child logs would be too noisy.
- Price and numeric comparison rules include the values they compared, the operator or window, and a short `reason` so a single rule trace line explains the decision.
- Stop rules include flat `key=value` decision fields such as `currentPrice`, `entryPrice`, `stopPrice`, `side`, trailing extremes, and configured amount or percentage fields.

## Choose the right series type

- Single-threaded backtests and deterministic local runs: `BaseBarSeries`
- Concurrent ingestion/evaluation pipelines: `ConcurrentBarSeries`

## Choose the right numeric model

- Precision-first workflows: `DecimalNum`
- Throughput-first workflows with accepted floating-point tradeoffs: `DoubleNum`

## Combine numeric signals

Use `BinaryOperationIndicator` for same-series arithmetic. The deprecated `CombineIndicator` also requires a shared backing series; matching index ranges on independent series are not sufficient.

Historical indicator reads can evict newer cached values. A backward jump past the cache capacity restarts the cache at the requested bar; read forward when evaluating consecutive bars.

## Choose the right correlation metric

All rolling correlation indicators live under
`org.ta4j.core.indicators.statistics` and return `NaN` when the requested
window is not ready or the statistic is undefined.

| Question | Indicator | Notes |
| --- | --- | --- |
| Are two continuous signals linearly related in the same window? | `CorrelationCoefficientIndicator` | Pearson-style baseline for dense, simultaneous numeric series |
| Is the relationship monotonic but not necessarily linear? | `SpearmanRankCorrelationIndicator` | Uses average ranks for ties before applying Pearson correlation |
| Do ordered samples agree when ties matter? | `KendallTauIndicator` | Rolling Kendall tau-b with tie correction |
| Does one signal lead or trail another by a fixed number of bars? | `LaggedCorrelationIndicator` | Positive lag means the first indicator leads the second |
| Do two signals share non-linear structure? | `DistanceCorrelationIndicator` | Builds centered pairwise distance matrices; `O(window^2)` per calculated index |
| Does knowing one discretized state reduce uncertainty about another? | `MutualInformationIndicator` | Equal-width bins for v1; reports natural-log mutual information in nats |
| Does correlation only matter inside a trend, volatility, or custom state? | `RegimeSegmentedCorrelationIndicator` | Filters each rolling window with an `Indicator<Boolean>` regime selector |

## Measure lead/lag, shape, and event dependence

Three complementary analyzers under `org.ta4j.core.indicators.statistics` and
`org.ta4j.core.analysis.event` answer relationship questions the rolling
indicators leave open:

- **Lead/lag structure over a lag range** —
  `LeadLagCorrelationIndicator` scans an inclusive lag range as a rolling
  indicator: `getValue(index)` is the selected lag's signed correlation and
  `getProfile(index)` returns the full `Profile` (one `Point` per lag,
  undefined lags retained), every lag tying for the best score, and one
  deterministic selected lag (smallest absolute, then smallest signed). The
  lag sign convention matches `LaggedCorrelationIndicator`: positive means
  the first indicator leads the second. The symmetric convenience
  constructor searches the normal `[-maximumLag, maximumLag]` range;
  selection policy picks the maximum signed or maximum absolute correlation,
  and the selected correlation always keeps its original sign.
- **Shape similarity under time distortion** —
  `DynamicTimeWarpingDistanceIndicator` computes the minimum-cost monotonic
  alignment between two rolling windows. The recommended configuration
  (`DynamicTimeWarpingDistanceIndicator.Config.shapeComparison(radius)`;
  see `LeadLagDtwEventAnalysisExample`) compares shapes (z-score
  normalization, squared local distance) inside a bounded Sakoe–Chiba band
  with path-length normalization; unconstrained warping is an explicit
  opt-in. A zero radius forces diagonal pointwise alignment; the reported
  cost is the sum or mean of the local costs, according to path-cost
  normalization. Complexity is `O(W * min(W, 2r + 1))` time and `O(W)`
  memory for window `W` and radius `r`.
- **Continuous predictor vs sparse current-or-future event** —
  `EventMutualInformationEvaluator` measures how much a continuous indicator
  state reduces uncertainty about whether a target event occurs in an
  explicit `[start, end]` bar window ahead of the sample (offset zero
  labels the sample's own bar; a positive start offset makes the window
  future-only). It reports raw MI (nats), target
  entropy, normalized MI (`MI / H(Y)`), event prevalence, and bin
  diagnostics. Equal-frequency binning never splits tied predictor values;
  a non-finite sample makes the result undefined instead of silently
  dropping data, and target windows never cross the evaluation partition
  boundary (no look-ahead into validation).

These tools describe association, not causation. The deterministic
cross-capability demo `ta4jexamples.analysis.LeadLagDtwEventAnalysisExample`
shows Net Momentum versus close price through all three lenses on a
committed daily BTC dataset.

## Choose the right parameter search engine

`org.ta4j.core.research.ParameterResearch` runs budget-exact parameter
searches from one fluent builder: declare typed domains, build a candidate
per evaluation window, score it with an objective, and rank the top
candidates against an untouched holdout window. All engines share one
contract — the evaluation budget is never exceeded, duplicate proposals and
cache hits are not charged, seeded engines are deterministic, and training
scores are computed from the training window only. With a holdout window
configured, `topK` evaluations are reserved from the budget for the holdout
rebuild, so objective calls across training and holdout stay budget-exact.

| Situation | Engine | Notes |
| --- | --- | --- |
| Small, enumerable space that must be covered completely | `SearchPlan.grid(maxEvaluations)` | Lazy Cartesian iteration in deterministic order; reports `SEARCH_SPACE_EXHAUSTED` once every combination has been proposed or processed, including those rejected by the normalizer or validator |
| Large or mixed integer/decimal/boolean/categorical space | `SearchPlan.genetic(maxEvaluations, seed)` | Tournament selection with domain-aware crossover/mutation and elitism; the seeded run-local RNG keeps runs reproducible |
| Large numeric-only space | `SearchPlan.particleSwarm(maxEvaluations, seed)` | Global-best swarm with velocity clamping; integer dimensions are rounded deterministically, and boolean/categorical domains are rejected before any evaluation |
| The objective is noisy, the space is trivial, or a single baseline would do | Do not optimize | Search cannot create predictive value; a hand-picked baseline checked on a holdout window is the cheaper honest answer |

See `ta4jexamples.backtesting.SimpleMovingAverageRangeBacktest` for a
backtest-scored workflow and
`ta4jexamples.research.RelationshipObjectiveSearchExample` for an
event-synchronization (F1) workflow with a one-line grid/GA/PSO switch.

## Run Elliott wave pattern research (maintainers)

The experimental Elliott pattern study (test scope, not public API) has a
launcher, `ElliottResearch`, that writes one relocatable run directory per run.
Prerequisites: JDK 25, Maven, and dependencies already cached; the `smoke`
recipe is offline and finishes in seconds. Run from the repository root.

Unix shells:

```bash
mvn -q -pl ta4j-core test-compile exec:java -Dexec.args="run smoke --out target/elliott-research/smoke"
mvn -q -pl ta4j-core test-compile exec:java -Dexec.args="summarize target/elliott-research/smoke"
mvn -q -pl ta4j-core test-compile exec:java -Dexec.args="inspect target/elliott-research/smoke '<key from comparisons.csv>'"
```

PowerShell (quote the whole `-D` argument):

```powershell
mvn -q -pl ta4j-core test-compile exec:java "-Dexec.args=run smoke --out target/elliott-research/smoke"
mvn -q -pl ta4j-core test-compile exec:java "-Dexec.args=summarize target/elliott-research/smoke"
mvn -q -pl ta4j-core test-compile exec:java "-Dexec.args=inspect target/elliott-research/smoke '<key from comparisons.csv>'"
```

Relative paths resolve against the directory you run Maven from, here the
repository root. Recipes: `smoke` (synthetic,
real-data trace on by default), `frozen-cf525` (the frozen study over the bundled
datasets) and `explore --source candles.json --recipe recipe.json` (your own
daily candles and study settings). Candle starts must share a daily cadence;
missing whole days are allowed, but intraday or duplicate starts are rejected.
Recipe asset, partition and detector labels (including robustness detectors) must
not begin with `=`, `+`, `-`, `@`, tab or carriage return; these prefixes would be
interpreted as formulas by spreadsheet CSV readers. Control characters and line
separators are rejected anywhere in these labels before artifacts are created.
Recipes' `activeRules` order is preserved in execution, individual ablations,
reports, comparisons and trace evidence.
Explore partitions must name and chronologically order `calibration`, `validation`
and `holdout`; permuting those phase names is rejected before creating artifacts.
`--trace off|real|selected-null-member` with
`--block L --member M` controls evidence capture; `--overwrite` reuses an existing
run directory. For `explore --overwrite`, move the source candles and recipe outside
managed artifact paths first, including paths reached through symbolic links; ordinary
unmanaged files such as `candles.json` and `recipe.json` inside the run directory are preserved.
`help` lists every option.

A run directory holds `run.json` (revision and whether the worktree was dirty,
recipe, configuration, dataset
sources and status), `reports/` (one study report per dataset),
`comparisons.csv` (one row per dataset, section, mode, detector, partition,
metric and null block length), `coverage.csv`, `summary.md`, `bars/` (one CSV
of the evaluated price bars per dataset, keyed by the source index the traces
use), `traces/`
(JSON lines per as-of bar) and `.run.lock`, which a run holds while it writes so
a second run into the same directory is refused. `summarize` validates run metadata
before creating a lock file, then holds the same lock while reading evidence and
replacing artifacts, refusing while a run is writing.
Metadata checkpoints and final `run.json` publication replace a completed sibling
temporary file atomically, preserving the previous valid metadata on write failure.
When a frozen-study dataset failure is handled and the run continues, any stale or partial
report file for that dataset is removed; directories at report paths and other completed
reports are preserved. Fail-fast calls retain checked I/O failures, while a failure in a
post-write completion callback does not remove the newly completed report.
Run and summary locks refuse symbolic links at `.run.lock`, including dangling links,
without creating or locking their targets outside the run directory.
Completed metadata binds `comparisons.csv` with `comparisonsSha256` and each listed trace
with its dataset's `traceSha256` map (relative trace path to SHA-256). `summarize` and
`inspect` verify the relevant digests before treating rows or traces as evidence:
removing an observation, even from another scope with a repaired footer, cannot silently
change support. Modified, mixed or older unbound bundles must be regenerated rather than
paired with the recorded provenance.
Comparison keys must also be unique: repeated keys are rejected even when their other
cells agree, rather than letting inspection and summary rebuilding select different rows.
Both commands require the complete comparison-key inventory derived from `run.json`:
every completed dataset's configured modes, detectors, partitions, applicable metrics and
null blocks, with no rows for failed or pending datasets. This check is independent of
trace capture and precedes key selection; missing or invented rows are a corrupt bundle,
not an unknown-key lookup. Asset, grammar, ordered rules, policy and requested null-member
count must also match the recorded family configuration.
Coverage bar totals and effective date bounds include only the configured partitions,
never the unrequested intervals between them. If every requested partition is empty,
coverage has zero bars and no effective dates even when the source has other bars.
Each comparison sets the observed value against a
null reference band of member-level 2.5%-97.5% quantiles and an empirical
reference rank; neither is a confidence interval or a p-value, and partitions
are never pooled. Rows validate nonnegative, reconciling member counts, finite ordered
nearest-rank quantiles (including shared positions for small ensembles), the observed-minus-median
difference, and an empirical rank on the `(valid + 1)` lattice consistent with those quantiles.
Availability must agree with the observed value, null block and valid-member count;
undefined observations and all-undefined ensembles remain explicitly unavailable.
The five rate metrics require nonnegative count support with numerator no greater than
denominator and an observed value exactly equal to their division. Only `0/0` represents
an undefined rate; the confirmation-lag and label-stability metrics have no count support.
`inspect` rebuilds a row's support from its trace and lists
counterexamples and rule disagreements. Every observation must match its trace
header's dataset and null-member coordinates and carry a status defined for its
record kind; required scope labels and as-of timestamps must be nonblank. Kernel
grammar scopes require topology records, and structural alternative grammar scopes
require alternative records, so a kind change cannot bypass topology evidence checks.
Observations
must have unique, strictly increasing as-of indices within each section, mode, grammar,
detector and partition; different scopes may be interleaved.
Topology status, candidate count and direction must agree: `COMPLETE` has one
candidate and its direction, `AMBIGUOUS` has 2-64 candidates and a null direction,
and all other states have no candidates. `FORMING` requires a wave direction;
the remaining states have a null direction.
`INSUFFICIENT_HISTORY` means fewer than two visible pivots, and ambiguous candidates
must have distinct keys. A forming span is a grammar-valid, contiguous trailing suffix
of at least three but fewer than the grammar's full pivot count, ending at the newest
visible pivot. A shorter valid suffix remains allowed after a disjoint completed window;
readers do not rerun selection or insist on a different, longer forming span.
Each candidate's rules must exactly match `activeRules` in order. Inspection also
binds the selected mode, every real cross-mode disagreement and the selected null member
to that mode's ordered rule list in `comparisons.csv`.
Real and null scopes both include the row's detector; a foreign detector cannot contribute
status tallies, metric values or supporting as-of bars, even when grammar and mode agree.
Scores are null except for `PASS`, whose recorded score, if present, is in `[0, 1]`.
Pivots require nonnegative, strictly increasing indices, finite prices and alternating
high/low types, with confirmation no earlier than the pivot and no later than the
observation's `asOfIndex`. Candidate placement must match a contiguous window of the
visible pivot view by index, type and exact numeric price, have the grammar's required number of
strictly ordered, alternating pivots, the expected origin type for its direction,
and strictly positive or negative legs in the grammar's declared pattern.
Candidate keys must
match the recorded grammar, direction and full
placement, and evidence versions must match the candidate key and serialized rules.
Alternative records always have a null direction; change-point-baseline records have
no visible pivots and bind their recorded status only to its corresponding label.
All these checks precede scope filtering. Trace capture
shares the immutable evidence consumed by report metrics rather than reevaluating
the same candidates.
Every observation also records the exact label set accumulated by the stability metric,
including topology candidate spans, forming spans, invalidation reasons and empty sets.
The reader reconstructs that set from the recorded outcome and candidate identities,
explicit forming bounds or invalidation explanation; competing grammar labels must match
their visible-pivot outcome. Duplicate or outcome-inconsistent labels are rejected before
scope filtering, not merely compared by their resulting stability average.
For `labelStabilityJaccard`, inspection recomputes the mean Jaccard similarity of adjacent
label sets (two empty sets have similarity 1), reports the transition count and verifies
the observed row rather than presenting only unrelated status tallies.
For `confirmationLagBars`, inspection uses only complete topology candidates, finds their
placed pivots in the captured visible pivots and averages each candidate's confirmation
lags before averaging across candidates, matching the producer's weighting. It verifies
the observed value, identifies the supporting as-of bars and reports a selected null
member's own mean separately from the ensemble reference.
For the occupancy, ambiguity and no-match rates, support is counted per as-of observation;
for evidence pass rate it is counted per rule evaluation on complete candidates, and
for joint pass rate per complete candidate with active rules. Inspection verifies each
rate's numerator, denominator and observed value, including unavailable `0/0` rows,
and refuses mismatches with the recapture diagnostic rather than displaying them as evidence.
A selected null member reports its own counts and rate (including `0/0 = NaN`), never
an asserted match against the real-data row or the ensemble reference.
Rates with no contributing observations, confirmation lag with no complete topology
candidates (including alternative grammars), and stability with no adjacent observations
are explicitly unavailable, not numeric matches. A single selected null-member trace
cannot reconstruct ensemble medians, bands or reference ranks; those remain the
recorded report's non-inferential reference, not claims about that member's trace.
All trace indices and coordinates must fit a signed 32-bit integer; the footer count must
match exactly without numeric narrowing. When the trace is missing,
truncated or corrupt, inspection exits with status 2 and prints the recapture
command, quoted for a POSIX shell.
The command carries `--expect-revision`, `--expect-fingerprint` and, for `explore`,
`--expect-source-sha256`, so a recapture against different code, a changed configuration
or edited candles fails instead of tracing different evidence. Revision-bound
recapture also requires a known revision and clean worktree, so uncommitted changes
or unverifiable provenance fail before inputs are read or artifacts created.
Check out the recorded revision in a separate clean worktree before recapturing an archived run.
If no trace was captured and the calibration tables cover the requested row, `inspect`
prints its calibration estimates with a "real trace not captured" note and exits with
status 0. Other detector, H2 and competing rows still require a trace.
Coverage marks a partition `partial` when it has no bars,
an internal gap, or missing data at either partition boundary longer than seven
bar periods, including the outermost requested boundaries; intentionally unrequested
intervals between partitions do not count.
`summarize` and `inspect` read only files that
resolve inside the run directory: a trace name that is absolute or climbs out with
`..`, or a run file or trace that is a link leaving the directory, is refused
(`inspect` exits with status 2; `summarize` reports such a trace as not captured),
and `summary.md` is replaced rather than written through, so a link planted at that
name never redirects the write. A run directory received from someone else is still
an untrusted local artifact; read it with the care you give any downloaded file.

`inspect` also prints a `Replay:` line: the `ElliottReplayInspector` command
(`ta4j-examples`) that steps through the row's trace bar by bar, showing the
confirmed pivots, every retained candidate and its rule results exactly as
recorded for that bar. Runs written before `bars/` existed print why replay is
unavailable; regenerate them. A run that retained only a `selected-null-member`
trace prints the command with `--trace selected-null-member`. See
`ta4j-examples/README.md`.

A `selected-null-member` trace additionally records each as-of bar of the
resampled member (`bar`: begin, end, open, high, low, close, volume), because
those prices exist nowhere else; replay shows them instead of the real series.

Every run also records causal forward-outcome evidence for enrolled `MOTIVE_5`
events (events enroll once per placement, when it first becomes visible to the
detector at its decision bar): `events.jsonl` (header, one lifecycle record per
event, completion footer), `outcomes.csv` (one row per event and horizon with the
structural label and the price outcome) and `outcomes-summary.csv` (per dataset,
stream, partition and horizon tallies, comparators and a non-overlapping
cohort). Horizons are clipped to the partition, so labels never read beyond it
and unresolved events are censored rather than counted as failures. Structural
labels are success, invalidated/withdrawn, expired or censored; price outcomes
report raw and direction-aligned returns, excursions, and target/invalidation
touch order under the research rule and the released
`ElliottWaveOutcomeLabeler` same-bar rule. Comparators are the unconditional and
momentum-matched forward returns on the same tape. Summaries report counts and
bounds only, never significance, because events overlap. Null-member events are
included for the member chosen with `--trace selected-null-member`. An `explore`
recipe may add an optional `"outcomes"` object
(`{"horizons":[5,20,60],"structuralMode":"all-rules","invalidation":"origin-pivot"}`;
`structuralMode` is `topology-only`, `all-rules`, or `+<rule>` for a rule in
`activeRules`, and a mode the run does not evaluate is rejected; `invalidation`
is `origin-pivot` or `origin-price`); the choices are recorded in `run.json` and
fixed before labels are read.

The frozen `frozen-cf525` recipe uses its preregistered `classical-all` mode
for structural completion; `smoke` and the default `explore` configuration
use `all-rules`. Outcome settings are validated against the selected runner's
mode names before the run begins.

An `explore` recipe may also add an optional `"calibration"` object
(`{"horizon":20,"fit":"calibration","validation":"validation","evaluation":"holdout","minGroups":3}`;
only `horizon` is required and it must be one of `outcomes.horizons`). Without it
a run is unchanged, every artifact above is identical apart from the fingerprint
that hashes the recipe. With it the run adds `calibration-tables.json`,
`calibration-predictions.csv`, `calibration-summary.csv`,
`calibration-reliability.csv` and an "Outcome calibration" section in `summary.md`.
`run.json` declares how many records each calibration artifact holds, so `summarize`
and `inspect` exit with status 2 and ask for a rerun when one is missing, header-only,
cut short, or a tables file lost a table, instead of reporting "No dataset produced
calibration evidence". The target is the structural label "the correction completes
before invalidation within `horizon` bars"; the only feature is the heuristic rule score
`pass/(pass+fail)` frozen at enrollment (pending, unavailable and not-applicable
rules are coverage states, not failures), kept as a separate field from the
estimated probability. The estimator is a five-bin smoothed weighted frequency
`(S + 1) / (W + 2)` per available-rule mask; each eligible alternative of one
decision bar weighs `1 / m`, and a bin with fewer than `minGroups` distinct
decision groups or without both a success and a failure abstains with the exact
reason and raw support instead of emitting a probability. Fitting is
chronological: the `validation` table is fitted on the `fit` partition and the
`evaluation` table on `fit` plus `validation`, and both use only labels whose
whole window had ended by the cutoff, so a score never uses a table fitted after
its decision bar. A candidate lineage (the same candidate key) that has any
fit-stage row is purged from the scored stage and counted in the `purged`
column of `calibration-summary.csv`, so one lineage never feeds both a table
and its score. A table is bound to the primary detector's actual
configuration (factory and parameters, not just its name) and momentum
lookback in addition to grammar, mode, rules and horizon, and `estimate`
rejects any other scope. Summaries report coverage, Brier and log-loss against
the unconditional base rate (reported as differences, never as significance),
and reliability bins for the group-weighted and non-overlapping-cohort views.
Estimates are marginal per alternative and are not normalised across
simultaneous alternatives. `inspect` shows each alternative's decision-time
estimate and fit support by default only for the scope the table was fitted on
(the primary detector's H1 `MOTIVE_5` rows); robustness-detector, H2 and
competing-grammar comparison keys print a "calibration not applicable to this
scope" line naming the differing field instead. It hides realised outcomes
unless `--retrospective` is given, and ranks by enrollment order unless
`--rank probability` asks for the estimate. This is calibration of a heuristic
score, not a forecast: poor calibration or worse-than-baseline loss are
reported results, and nothing here claims predictive efficacy.

### Parent/child scale relations (`CF-588`)

An `explore` recipe may add a `hierarchy` to ask whether a coarse-scale impulse
is subdivided at a finer scale:

```json
"hierarchy": {
  "scales": [
    {"detector": "fractal-w8", "degree": "intermediate", "timeframe": "PT24H"},
    {"detector": "fractal-w3", "degree": "minor", "timeframe": "PT24H"}
  ],
  "interiorAnchors": "contiguous",
  "edgeCap": 256
}
```

Scales are ordered coarse to fine (at most three); each `detector` names the
recipe's primary or a robustness detector; a name used by both must carry one
identical definition, otherwise the recipe is rejected. `degree` is an optional
informational label that is recorded as given and never validated or inferred.
`timeframe` (an ISO-8601 duration) is optional and, when present, must match the
dataset's bar period; scales are not resampled. The scales share one detector
replay per detector with the study sections, so enabling a hierarchy does not
re-run detection. For every completed parent motive leg the run records the
child pivots strictly inside it and the child grammar they form, tests the
interior with the wave rules (wave 2 origin, wave 3 not shortest, wave 4
non-overlap, wave 5 divergence) and stores an edge with a state:
`contained-only`, `pending-confirmation`, `subdivision-supported`,
`conflicting-evidence` or `not-nested`. `interiorAnchors: allow-skipped` tolerates
skipped child anchors; the default `contiguous` does not.

Relations are causal. An edge exists only from the bar where the parent leg and
every child anchor it uses are confirmed (`availableAt`), and the replayed state at
any bar equals what a run truncated to that bar would have produced. A parent
revision or retirement ends its edges with `parent-revised` or `parent-retired`.
Artifacts are bounded by `edgeCap`; every frame reports retained, omitted and
unexamined counts. Relations are research evidence only, not trading signals.

Artifacts: `relations/<dataset>.jsonl` (header, `frame` lines, footer with totals)
and a "Scale relations" section in `summary.md`. Inspect with
`ElliottResearch relations <runDir> <dataset> [--as-of IDX] [--limit N] [--edge KEY]`
(exit 2 when the file is missing, incomplete, corrupt or from another run). Replay
checks integer indices, counters and limits without narrowing, including footer statistics;
the footer's frame count must match exactly. Opaque edge and candidate references must keep
their 32-digit lowercase-hex keys and matching `key@hash` versions; this checks
stored references, not candidate contents absent from the sidecar. Dataset, partition
and parent/child scale labels must be nonblank JSON strings. Each printed edge
lists its child pivots with their confirmation bars and every predicate with its
explanation, and says so when more child pivots exist than the sidecar stores. Runs without a
`hierarchy` write no `relations/` directory.

### Corrective families (`CF-589`, experimental)

On top of a `hierarchy`, an `explore` recipe may opt into corrective-family
experiments. Each profile is a strict, independently selectable hypothesis, not
a general Elliott law:

```json
"families": {
  "profiles": [
    {"id": "zigzag"},
    {"id": "regular-flat", "minRetracement": "0.9", "maxOvershoot": "0.1"},
    {"id": "expanded-flat"},
    {"id": "contracting-triangle"}
  ],
  "maxCompositions": 8
}
```

`zigzag` expects 5-3-5 child subdivision, `regular-flat` and `expanded-flat` 3-3-5,
and `contracting-triangle` 3-3-3-3-3 inside a strictly contracting envelope. Only
`regular-flat` has tolerance bands; they are declared experimental settings, not
fitted optima, and the declared values are part of the run's identity. The
profiles judge the candidates of each parent scale with the relation edges to its
adjacent finer scale, so `families` requires `hierarchy` and the recipe is rejected otherwise.
It also requires `"interiorAnchors": "contiguous"` (the default): a family child sequence may
not skip interior pivots, so a recipe that combines `families` with `allow-skipped` is rejected.
Unsupported variants (diagonals, combinations, running or expanding triangles)
have no profile and are never approximated by another one.

Every verdict carries the profile id and revision, the envelope predicates over
the parent's normalized prices, and for each parent leg the child edges consulted
(key, version, state, availability bar) with the leg's subdivision state. The
status is `verified` (envelope and every leg proven), `shape-compatible` (envelope
passes, subdivision pending or without evidence), `outside-profile` (a statement
about that profile only) or `unavailable`. A parent that fails its base count is
never rescued by a family, nothing here forecasts a continuation, and a verdict is
not a trading signal. Verdicts are causal: they appear only from the bar at which
the parent and every consulted child edge are available. Compositions are bounded
by `maxCompositions` and the relations `edgeCap`; frames report when either bound
truncated the evidence. Verdicts are observed on the real series only, so the file
states `comparisonStatus: descriptive`: there are no matched real/null comparison
rows, and verdict counts must not be ranked across profiles or read as efficacy.

Artifacts: `families/<dataset>.jsonl` and a "Corrective families (experimental)"
section in `summary.md`. Inspect with
`ElliottResearch families <runDir> <dataset> [--as-of IDX] [--limit N] [--verdict KEY]`
(exit 2 when the file is missing, incomplete, corrupt or from another run). The same
exact integer and footer checks as relations apply to verdicts and their child edges,
including availability bars, leg indices, composition counts and footer statistics.
Stored verdict, candidate, child-edge and composition references require 32-digit
lowercase-hex keys and matching `key@hash` versions where present; these checks do
not reconstruct candidate contents absent from the sidecar. Dataset, partition,
coverage-group, profile, profile-revision and parent-scale labels must be nonblank
JSON strings; profile revisions remain labels, not hashes. Runs without
`families` write no `families/` directory, and every other artifact is
byte-identical apart from the recipe fingerprint that covers the declared
profiles.

## Companion user guides

- Backtesting: https://ta4j.github.io/ta4j-wiki/Backtesting.html
- Live trading: https://ta4j.github.io/ta4j-wiki/Live-trading.html
- Risk/criteria: https://ta4j.github.io/ta4j-wiki/Analysis-Criteria-and-Risk-Metrics.html

## Borrowing costs and valuation

`LinearBorrowingCostModel(feePerPeriod)` charges entry trade value times index
distance times `feePerPeriod`. A period is one index step, not a calendar day.
The rate is supplied in those units: timestamps, later marks, weekends and
holidays do not change the arithmetic. The default applies only to short
positions; `LONG_ONLY` and `BOTH` are opt-in alternatives. An open position needs
an observation index. The price/amount overload returns zero because it cannot
determine the holding duration.

For example, borrowing two assets at an entry price of 100 for four index steps
at 1% per step costs 8, even if the exit price is 250. A Friday-to-Monday hold
spanning one index step costs 2 with those same inputs; it does not automatically
charge for three calendar days, so do not supply a daily or annual rate.

`BorrowingCostModel` charges `rate * mark * held quantity` at each of the venue's
own accrual times instead. The rate is per accrual, and an `AccrualSchedule` says
when the venue accrues:

| Venue convention | Schedule |
| -- | -- |
| Around the clock, hourly | `AccrualSchedule.every(Duration.ofHours(1))` |
| Every calendar day, weekends included | `AccrualSchedule.daily(time, zone)` |
| Trading calendar: none on holidays, several on some days | `AccrualSchedule.daily(time, zone, accrualsPerDate)` |
| Anything else | your own `AccrualSchedule` |

Each accrual uses the rate and mark of the last bar ended by then. Ten shares
shorted at Friday's close of 110 with a rate of `0.36 / 360` cost 1.10 per day,
so 3.30 by Monday's close with a midnight schedule. Pass indicators for
historical rates or another mark, such as a 102% collateral mark. A missing rate,
mark or entry bar makes the cost `NaN` instead of undercharging, so keep the bars
of the whole hold when limiting the series length. ta4j ships no venue rates or
holiday calendars. Use `FundingCostModel` for perpetual futures funding, which
one side pays to the other.

Fair-value/NAV marks remain the default and intentionally exclude hypothetical
exit costs. Accrued borrowing and realized transaction fees are distinct from a
liquidation estimate. This documentation introduces no liquidation output,
estimated-exit-fee deduction or default migration.
