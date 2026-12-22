/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.analysis.cost.CostModel;
import org.ta4j.core.analysis.cost.RecordedTradeCostModel;
import org.ta4j.core.analysis.cost.ZeroCostModel;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Unified {@link TradingRecord} implementation used for backtest and live
 * flows.
 *
 * <p>
 * This class combines classic index/price/amount operations with fill-aware
 * {@link #operate(Trade)} support, so a single record type can model both
 * simulated and live execution behavior.
 * </p>
 *
 * <p>
 * Usage guidance:
 * </p>
 * <ul>
 * <li>Backtests with synthetic fills: use index/price/amount operations through
 * strategy runners.</li>
 * <li>Broker-confirmed fills: use {@link #operate(TradeFill)} or
 * {@link #operate(Trade)}.</li>
 * <li>Lot matching behavior is controlled by {@link ExecutionMatchPolicy}.</li>
 * </ul>
 *
 * @since 0.22.2
 */
public class BaseTradingRecord implements TradingRecord {

    @Serial
    private static final long serialVersionUID = 7960596064337713648L;

    private static final Gson GSON = new Gson();

    private transient ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final TradeType startingType;
    private final ExecutionMatchPolicy matchPolicy;
    private transient CostModel transactionCostModel;
    private transient CostModel holdingCostModel;
    private final PositionBook positionBook;
    private final Integer startIndex;
    private final Integer endIndex;
    private String name;
    private int nextTradeIndex;
    private transient List<Trade> tradesCache;
    private transient long tradesCacheVersion;
    private long modificationCount;
    private transient List<Position> closedPositionsCache;
    private transient long closedPositionsCacheVersion;
    private Num totalFees;
    private transient NumFactory numFactory;
    private long nextSequence;

    /** Constructor with {@link #startingType} = BUY and FIFO matching. */
    public BaseTradingRecord() {
        this(defaultRecordConfig(TradeType.BUY));
    }

    /**
     * Constructor with {@link #startingType} = BUY and FIFO matching.
     *
     * @param name record name
     */
    public BaseTradingRecord(String name) {
        this(defaultRecordConfig(TradeType.BUY));
        this.name = name;
    }

    /**
     * Constructor.
     *
     * @param name      record name
     * @param tradeType entry trade type
     */
    public BaseTradingRecord(String name, TradeType tradeType) {
        this(defaultRecordConfig(tradeType));
        this.name = name;
    }

    /**
     * Constructor with FIFO matching.
     *
     * @param startingType entry trade type
     */
    public BaseTradingRecord(TradeType startingType) {
        this(defaultRecordConfig(startingType));
    }

    /**
     * Constructor with FIFO matching.
     *
     * @param startingType         entry trade type
     * @param transactionCostModel transaction cost model
     * @param holdingCostModel     holding cost model
     */
    public BaseTradingRecord(TradeType startingType, CostModel transactionCostModel, CostModel holdingCostModel) {
        this(startingType, ExecutionMatchPolicy.FIFO, transactionCostModel, holdingCostModel, null, null);
    }

    /**
     * Constructor with FIFO matching.
     *
     * @param startingType         entry trade type
     * @param startIndex           optional start index
     * @param endIndex             optional end index
     * @param transactionCostModel transaction cost model
     * @param holdingCostModel     holding cost model
     */
    public BaseTradingRecord(TradeType startingType, Integer startIndex, Integer endIndex,
            CostModel transactionCostModel, CostModel holdingCostModel) {
        this(startingType, ExecutionMatchPolicy.FIFO, transactionCostModel, holdingCostModel, startIndex, endIndex);
    }

    /**
     * Constructor.
     *
     * @param startingType         entry trade type
     * @param matchPolicy          lot matching policy
     * @param transactionCostModel transaction cost model
     * @param holdingCostModel     holding cost model
     * @param startIndex           optional start index
     * @param endIndex             optional end index
     */
    public BaseTradingRecord(TradeType startingType, ExecutionMatchPolicy matchPolicy, CostModel transactionCostModel,
            CostModel holdingCostModel, Integer startIndex, Integer endIndex) {
        this(recordConfig(startingType, matchPolicy, transactionCostModel, holdingCostModel, startIndex, endIndex));
    }

    private BaseTradingRecord(RecordConfig config) {
        this.startingType = config.startingType();
        this.matchPolicy = config.matchPolicy();
        this.transactionCostModel = config.transactionCostModel();
        this.holdingCostModel = config.holdingCostModel();
        this.positionBook = config.positionBook();
        this.startIndex = config.startIndex();
        this.endIndex = config.endIndex();
        this.nextTradeIndex = config.nextTradeIndex();
        this.modificationCount = config.modificationCount();
        this.totalFees = config.totalFees();
        this.numFactory = config.numFactory();
        this.nextSequence = config.nextSequence();
    }

    private static RecordConfig recordConfig(TradeType startingType, ExecutionMatchPolicy matchPolicy,
            CostModel transactionCostModel, CostModel holdingCostModel, Integer startIndex, Integer endIndex) {
        Objects.requireNonNull(startingType, "startingType");
        Objects.requireNonNull(matchPolicy, "matchPolicy");
        CostModel resolvedTransactionCostModel = defaultCostModel(transactionCostModel);
        CostModel resolvedHoldingCostModel = defaultCostModel(holdingCostModel);
        PositionBook positionBook = new PositionBook(startingType, matchPolicy, resolvedTransactionCostModel,
                resolvedHoldingCostModel);
        return new RecordConfig(startingType, matchPolicy, resolvedTransactionCostModel, resolvedHoldingCostModel,
                positionBook, startIndex, endIndex, 0, 0L, null, null, 0L);
    }

    private static RecordConfig defaultRecordConfig(TradeType startingType) {
        return recordConfig(startingType, ExecutionMatchPolicy.FIFO, new ZeroCostModel(), new ZeroCostModel(), null,
                null);
    }

    /**
     * Constructor.
     *
     * @param trades trades to record (must not be empty)
     */
    public BaseTradingRecord(Trade... trades) {
        this(tradesConfig(trades));
    }

    /**
     * Constructor.
     *
     * @param position position to record (entry required)
     * @since 0.22.2
     */
    public BaseTradingRecord(Position position) {
        this(positionConfig(position));
    }

    /**
     * Constructor.
     *
     * <p>
     * Recorded holding costs are kept; modeled costs become zero.
     *
     * @param positions positions to record (must not be empty)
     * @since 0.22.2
     */
    public BaseTradingRecord(List<Position> positions) {
        this(positionsConfig(positions));
    }

    /**
     * Constructor.
     *
     * @param transactionCostModel transaction cost model
     * @param holdingCostModel     holding cost model
     * @param trades               trades to record (must not be empty)
     */
    public BaseTradingRecord(CostModel transactionCostModel, CostModel holdingCostModel, Trade... trades) {
        this(tradesConfig(transactionCostModel, holdingCostModel, trades));
    }

    private static RecordConfig positionConfig(Position position) {
        Objects.requireNonNull(position, "position must not be null");
        if (position.getHoldingCostModel() instanceof RecordedHoldingCostModel recorded) {
            BaseTradingRecord initialized = new BaseTradingRecord(position.getEntry().getType(),
                    defaultCostModel(position.getTransactionCostModel()), recorded.modeled);
            initialized.recordProjectedPosition(position, Integer.MAX_VALUE);
            return initialized.toRecordConfig();
        }
        return tradesConfig(defaultCostModel(position.getTransactionCostModel()),
                defaultCostModel(position.getHoldingCostModel()), positionToTrades(position));
    }

    private static RecordConfig positionsConfig(List<Position> positions) {
        Objects.requireNonNull(positions, "positions must not be null");
        if (positions.isEmpty()) {
            throw new IllegalArgumentException("At least one position is required");
        }
        BaseTradingRecord initialized = new BaseTradingRecord(entryOf(positions.getFirst()).getType());
        for (Position position : positions) {
            if (position.getExit() != null) {
                initialized.recordProjectedPosition(position, Integer.MAX_VALUE);
            }
        }
        for (Position position : positions) {
            if (position.getExit() == null) {
                initialized.recordProjectedPosition(position, Integer.MAX_VALUE);
            }
        }
        return initialized.toRecordConfig();
    }

    private static RecordConfig tradesConfig(Trade... trades) {
        return tradesConfig(new ZeroCostModel(), new ZeroCostModel(), trades);
    }

    private static RecordConfig tradesConfig(CostModel transactionCostModel, CostModel holdingCostModel,
            Trade... trades) {
        TradeType startingType = validateTrades(trades);
        BaseTradingRecord initialized = new BaseTradingRecord(recordConfig(startingType, ExecutionMatchPolicy.FIFO,
                transactionCostModel, holdingCostModel, null, null));
        for (Trade trade : trades) {
            initialized.operate(trade);
        }
        return initialized.toRecordConfig();
    }

    private RecordConfig toRecordConfig() {
        return new RecordConfig(startingType, matchPolicy, transactionCostModel, holdingCostModel, positionBook,
                startIndex, endIndex, nextTradeIndex, modificationCount, totalFees, numFactory, nextSequence);
    }

    @Override
    public TradeType getStartingType() {
        return startingType;
    }

    /**
     * @return lot matching policy
     * @since 0.22.4
     */
    public ExecutionMatchPolicy getMatchPolicy() {
        return matchPolicy;
    }

    @Override
    public String getName() {
        return name;
    }

    /**
     * Sets record name.
     *
     * @param name name
     * @since 0.22.4
     */
    public void setName(String name) {
        this.name = name;
    }

    /**
     * Records one trade using an auto-incremented index.
     *
     * <p>
     * Use {@link #operate(Trade)} in new code.
     * </p>
     *
     * @param trade trade to record
     * @since 0.22.4
     */
    @Deprecated(since = "0.22.4", forRemoval = true)
    public void recordFill(Trade trade) {
        operate(tradeWithAssignedIndex(trade, nextIndex()));
    }

    /**
     * Records one trade using an explicit index.
     *
     * <p>
     * Use {@link #operate(Trade)} in new code.
     * </p>
     *
     * @param index trade index
     * @param trade trade to record
     * @since 0.22.4
     */
    @Deprecated(since = "0.22.4", forRemoval = true)
    public void recordFill(int index, Trade trade) {
        operate(tradeWithAssignedIndex(trade, index));
    }

    /**
     * Records one execution fill.
     *
     * <p>
     * Use {@link #operate(TradeFill)} in new code.
     * </p>
     *
     * @param fill execution fill
     * @since 0.22.4
     */
    @Deprecated(since = "0.22.4", forRemoval = true)
    public void recordExecutionFill(TradeFill fill) {
        operate(fill);
    }

    @Override
    public void operate(Trade trade) {
        Objects.requireNonNull(trade, "trade");
        Objects.requireNonNull(trade.getType(), "trade.type");
        lock.writeLock().lock();
        try {
            List<TradeFill> fills = Trade.executionFillsOf(trade);
            List<PlannedTradeFill> plannedTradeFills = planTradeFills(trade, fills);
            for (PlannedTradeFill plannedTradeFill : plannedTradeFills) {
                applyTradeInternal(plannedTradeFill.index(), plannedTradeFill.trade(), -1L);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void operate(int index, Num price, Num amount) {
        lock.writeLock().lock();
        try {
            TradeType tradeType = positionBook.hasOpenLots() ? startingType.complementType() : startingType;
            applySyntheticInternal(index, tradeType, price, amount, transactionCostModel);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean enter(int index, Num price, Num amount) {
        lock.writeLock().lock();
        try {
            if (positionBook.hasOpenLots()) {
                return false;
            }
            applySyntheticInternal(index, startingType, price, amount, transactionCostModel);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean exit(int index, Num price, Num amount) {
        lock.writeLock().lock();
        try {
            if (!positionBook.hasOpenLots()) {
                return false;
            }
            applySyntheticInternal(index, startingType.complementType(), price, amount, transactionCostModel);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public CostModel getTransactionCostModel() {
        return transactionCostModel;
    }

    @Override
    public CostModel getHoldingCostModel() {
        return holdingCostModel;
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Recorded costs add to the holding cost model; use {@link ZeroCostModel} to
     * avoid double counting.
     *
     * @since 0.30.2
     */
    @Override
    public void recordHoldingCost(int index, Num cost) {
        Objects.requireNonNull(cost, "cost");
        if (!Num.isFinite(cost)) {
            throw new IllegalArgumentException("cost must be finite");
        }
        lock.writeLock().lock();
        try {
            if (cost.isZero()) {
                return;
            }
            positionBook.recordHoldingCost(index, cost);
            nextTradeIndex = Math.max(nextTradeIndex, index + 1);
            modificationCount++;
        } finally {
            lock.writeLock().unlock();
        }
    }

    void recordProjectedPosition(Position position, int finalIndex) {
        lock.writeLock().lock();
        try {
            operate(entryOf(position));
            if (position.getHoldingCostModel() instanceof RecordedHoldingCostModel recorded) {
                PositionBook.PositionLot lot = positionBook.openLots.getLast();
                for (IndexedHoldingCost cost : recorded.costs) {
                    if (cost.index() > finalIndex) {
                        break;
                    }
                    lot.holdingCosts = addHoldingCost(lot.holdingCosts, cost.index(), cost.cost());
                    nextTradeIndex = Math.max(nextTradeIndex, cost.index() + 1);
                    modificationCount++;
                }
            }
            if (position.getExit() != null) {
                operate(position.getExit());
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<Position> getPositions() {
        return closedPositionsSnapshot();
    }

    @Override
    public Position getCurrentPosition() {
        return currentPositionView();
    }

    @Override
    public List<Trade> getTrades() {
        return tradesSnapshot();
    }

    @Override
    public Trade getLastEntry() {
        return lastRecordedEntrySnapshot();
    }

    @Override
    public Trade getLastExit() {
        return lastRecordedExitSnapshot();
    }

    @Override
    public Integer getStartIndex() {
        return startIndex;
    }

    @Override
    public Integer getEndIndex() {
        return endIndex;
    }

    /**
     * Returns open positions.
     *
     * @return open positions
     * @since 0.22.4
     */
    @Override
    public List<Position> getOpenPositions() {
        return openPositionsSnapshot();
    }

    /**
     * Returns the aggregated net open position.
     *
     * @return net open position, or {@code null} when no lots are open
     * @since 0.22.4
     */
    @Override
    @Deprecated(since = "0.22.4")
    public Position getNetOpenPosition() {
        return netOpenPositionSnapshot();
    }

    /**
     * @return summed execution costs/fees across all recorded trades
     * @since 0.22.4
     */
    public Num getTotalFees() {
        return totalFeesSnapshot();
    }

    @Override
    public Num getRecordedTotalFees() {
        return getTotalFees();
    }

    DebugSnapshot debugSnapshot() {
        return new DebugSnapshot(startingType, tradesSnapshot(), closedPositionsSnapshot(), currentPositionView(),
                openPositionsSnapshot(), netOpenPositionSnapshot(), totalFeesSnapshot());
    }

    private int nextIndex() {
        lock.writeLock().lock();
        try {
            return nextTradeIndex++;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private List<PlannedTradeFill> planTradeFills(Trade trade, List<TradeFill> fills) {
        if (fills.isEmpty()) {
            throw new IllegalArgumentException("trade must expose at least one fill");
        }
        TradeType tradeType = trade.getType();
        ExecutionSide tradeSide = sideOf(tradeType);
        ExecutionSide openSide = currentOpenSide();
        boolean isExit = openSide != null && tradeSide != openSide;
        int earliestExitIndex = Integer.MAX_VALUE;
        Position netOpenPosition = positionBook.netOpenPosition();
        int plannedNextIndex = nextTradeIndex;
        Num totalAmount = fills.getFirst().price().getNumFactory().zero();
        List<PlannedTradeFill> plannedTradeFills = new ArrayList<>(fills.size());
        for (TradeFill fill : fills) {
            PlannedTradeFill plannedTradeFill = planTradeFill(tradeType, tradeSide, fill, trade.getOrderId(),
                    trade.getCorrelationId(), trade.getTime(), plannedNextIndex);
            plannedTradeFills.add(plannedTradeFill);
            plannedNextIndex = Math.max(plannedNextIndex, plannedTradeFill.index() + 1);
            if (isExit) {
                earliestExitIndex = Math.min(earliestExitIndex, plannedTradeFill.index());
            }
            totalAmount = totalAmount.plus(plannedTradeFill.trade().getAmount());
        }
        if (isExit && netOpenPosition != null && totalAmount.isGreaterThan(netOpenPosition.getEntry().getAmount())) {
            throw new IllegalArgumentException("Exit amount " + totalAmount + " exceeds open position amount "
                    + netOpenPosition.getEntry().getAmount());
        }
        if (isExit) {
            positionBook.validateExitIndex(earliestExitIndex);
        }
        return List.copyOf(plannedTradeFills);
    }

    private PlannedTradeFill planTradeFill(TradeType tradeType, ExecutionSide tradeSide, TradeFill fill,
            String tradeOrderId, String tradeCorrelationId, Instant tradeTime, int plannedNextIndex) {
        if (fill.side() != null && fill.side() != tradeSide) {
            throw new IllegalArgumentException("Fill side " + fill.side() + " does not match trade type " + tradeType);
        }
        if (fill.price() == null || fill.price().isNaN()) {
            throw new IllegalArgumentException("Fill price must be set");
        }
        int resolvedIndex = fill.index() >= 0 ? fill.index() : plannedNextIndex;
        Instant executionTime = resolveExecutionTime(fill.time(), tradeTime);
        String orderId = chooseValue(fill.orderId(), tradeOrderId);
        String correlationId = chooseValue(fill.correlationId(), tradeCorrelationId);
        Num normalizedAmount = normalizeRecordedAmount(fill.amount(), fill.price());
        Num normalizedFee = normalizeFee(fill.fee(), fill.price());
        Trade plannedTrade = recordedTrade(resolvedIndex, executionTime, fill.price(), normalizedAmount, normalizedFee,
                tradeSide, orderId, correlationId);
        validateFill(plannedTrade);
        return new PlannedTradeFill(resolvedIndex, plannedTrade);
    }

    private Trade tradeWithAssignedIndex(Trade trade, int index) {
        Objects.requireNonNull(trade, "trade");
        List<TradeFill> fills = Trade.executionFillsOf(trade);
        if (fills.isEmpty()) {
            throw new IllegalArgumentException("trade must expose at least one fill");
        }
        int firstIndex = fills.getFirst().index() >= 0 ? fills.getFirst().index() : 0;
        List<TradeFill> indexedFills = new ArrayList<>(fills.size());
        for (int i = 0; i < fills.size(); i++) {
            TradeFill fill = fills.get(i);
            int assignedIndex = fill.index() >= 0 ? index + (fill.index() - firstIndex) : index + i;
            indexedFills.add(new TradeFill(assignedIndex, fill.time(), fill.price(), fill.amount(), fill.fee(),
                    fill.side(), chooseValue(fill.orderId(), trade.getOrderId()),
                    chooseValue(fill.correlationId(), trade.getCorrelationId())));
        }
        if (indexedFills.size() == 1) {
            TradeFill fill = indexedFills.getFirst();
            if (fill.price() == null || fill.price().isNaN()) {
                throw new IllegalArgumentException("Fill price must be set");
            }
            return recordedTrade(fill.index(), resolveExecutionTime(fill.time(), trade.getTime()), fill.price(),
                    fill.amount(), normalizeFee(fill.fee(), fill.price()),
                    fill.side() == null ? sideOf(trade.getType()) : fill.side(), fill.orderId(), fill.correlationId());
        }
        return Trade.fromFills(trade.getType(), indexedFills, trade.getCostModel());
    }

    private void applyTradeInternal(int index, Trade trade, long sequence) {
        Objects.requireNonNull(trade, "trade");
        if (index < 0) {
            throw new IllegalArgumentException("index must be >= 0");
        }
        validateFill(trade);
        Num fee = feeOf(trade);
        Num price = trade.getPricePerAsset();
        lock.writeLock().lock();
        try {
            long appliedSequence = sequence >= 0 ? sequence : nextSequence;

            ExecutionSide tradeSide = sideOf(trade.getType());
            ExecutionSide openSide = currentOpenSide();
            if (openSide == null || tradeSide == openSide) {
                positionBook.recordEntry(index, trade, appliedSequence);
            } else {
                positionBook.recordExit(index, trade, appliedSequence);
            }
            // Advance the counters only once the book has accepted the trade, so a
            // rejected exit leaves them unchanged.
            nextTradeIndex = Math.max(nextTradeIndex, index + 1);
            nextSequence = Math.max(nextSequence, appliedSequence + 1);

            if ((numFactory == null || numFactory.one().isNaN()) && price != null && !price.isNaN()) {
                numFactory = price.getNumFactory();
            }
            if (totalFees == null) {
                totalFees = defaultNumFactory().zero();
            }
            totalFees = totalFees.plus(fee);
            modificationCount++;
            tradesCache = null;
            closedPositionsCache = null;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void applySyntheticInternal(int index, TradeType type, Num price, Num amount,
            CostModel transactionCostModel) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(transactionCostModel, "transactionCostModel");
        Num normalizedAmount = normalizeSyntheticAmount(amount);
        ExecutionSide openSide = currentOpenSide();
        if (openSide != null && sideOf(type) != openSide) {
            positionBook.validateExitIndex(index);
        }
        applyTradeInternal(index, new BaseTrade(index, type, price, normalizedAmount, transactionCostModel), -1L);
    }

    private ExecutionSide currentOpenSide() {
        Position net = positionBook.netOpenPosition();
        if (net == null || !net.isOpened()) {
            return null;
        }
        return sideOf(net.getEntry().getType());
    }

    /**
     * Returns the open positions as freshly built {@link Position} snapshots. Each
     * call rebuilds the list so callers never share mutable position instances with
     * the record or with other calls.
     */
    private List<Position> openPositionsSnapshot() {
        lock.readLock().lock();
        try {
            return List.copyOf(positionBook.openPositions());
        } finally {
            lock.readLock().unlock();
        }
    }

    private Position netOpenPositionSnapshot() {
        lock.readLock().lock();
        try {
            return positionBook.netOpenPosition();
        } finally {
            lock.readLock().unlock();
        }
    }

    private List<Position> closedPositionsSnapshot() {
        lock.readLock().lock();
        try {
            if (closedPositionsCache != null && closedPositionsCacheVersion == modificationCount) {
                return closedPositionsCache;
            }
        } finally {
            lock.readLock().unlock();
        }
        lock.writeLock().lock();
        try {
            if (closedPositionsCache == null || closedPositionsCacheVersion != modificationCount) {
                closedPositionsCache = List.copyOf(positionBook.closedPositions());
                closedPositionsCacheVersion = modificationCount;
            }
            return closedPositionsCache;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private Position currentPositionView() {
        lock.readLock().lock();
        try {
            Position net = positionBook.netOpenPosition();
            if (net == null || !net.isOpened()) {
                return new Position(startingType, transactionCostModel, holdingCostModel);
            }
            return net;
        } finally {
            lock.readLock().unlock();
        }
    }

    private List<Trade> tradesSnapshot() {
        lock.readLock().lock();
        try {
            if (tradesCache != null && tradesCacheVersion == modificationCount) {
                return tradesCache;
            }
        } finally {
            lock.readLock().unlock();
        }
        lock.writeLock().lock();
        try {
            if (tradesCache != null && tradesCacheVersion == modificationCount) {
                return tradesCache;
            }
            tradesCache = List.copyOf(buildTrades());
            tradesCacheVersion = modificationCount;
            return tradesCache;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private List<Trade> buildTrades() {
        List<SequencedTrade> trades = new ArrayList<>();
        for (PositionBook.ClosedPosition closed : positionBook.closedPositionsWithSequence()) {
            trades.add(new SequencedTrade(closed.position().getEntry(), closed.entrySequence()));
            trades.add(new SequencedTrade(closed.position().getExit(), closed.exitSequence()));
        }
        for (SequencedTrade openEntry : positionBook.openEntryTradesWithSequence()) {
            trades.add(openEntry);
        }
        trades.sort(Comparator.comparingInt((SequencedTrade trade) -> trade.trade().getIndex())
                .thenComparingLong(SequencedTrade::sequence));
        return trades.stream().map(SequencedTrade::trade).toList();
    }

    private Trade lastRecordedEntrySnapshot() {
        lock.readLock().lock();
        try {
            SequencedTrade candidate = null;
            for (PositionBook.ClosedPosition closed : positionBook.closedPositionsWithSequence()) {
                candidate = newerTrade(candidate, closed.position().getEntry(), closed.entrySequence());
            }
            for (SequencedTrade openEntry : positionBook.openEntryTradesWithSequence()) {
                candidate = newerTrade(candidate, openEntry.trade(), openEntry.sequence());
            }
            return candidate == null ? null : candidate.trade();
        } finally {
            lock.readLock().unlock();
        }
    }

    private Trade lastRecordedExitSnapshot() {
        lock.readLock().lock();
        try {
            SequencedTrade candidate = null;
            for (PositionBook.ClosedPosition closed : positionBook.closedPositionsWithSequence()) {
                candidate = newerTrade(candidate, closed.position().getExit(), closed.exitSequence());
            }
            return candidate == null ? null : candidate.trade();
        } finally {
            lock.readLock().unlock();
        }
    }

    private static SequencedTrade newerTrade(SequencedTrade current, Trade trade, long sequence) {
        if (trade == null) {
            return current;
        }
        if (current == null || sequence > current.sequence()) {
            return new SequencedTrade(trade, sequence);
        }
        return current;
    }

    private Num totalFeesSnapshot() {
        lock.readLock().lock();
        try {
            if (totalFees == null) {
                NumFactory factory = numFactory == null ? DoubleNumFactory.getInstance() : numFactory;
                return factory.zero();
            }
            return totalFees;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public String toString() {
        JsonObject json = new JsonObject();
        json.addProperty("name", name);
        json.addProperty("startingType", startingType.name());
        json.addProperty("matchPolicy", matchPolicy.name());
        json.addProperty("startIndex", startIndex);
        json.addProperty("endIndex", endIndex);
        json.addProperty("nextTradeIndex", nextTradeIndex);
        json.addProperty("openPositionCount", openPositionsSnapshot().size());
        json.addProperty("closedPositionCount", closedPositionsSnapshot().size());
        json.addProperty("totalFees", getTotalFees().toString());

        List<Trade> trades = tradesSnapshot();
        json.addProperty("tradeCount", trades.size());
        JsonArray tradesJson = new JsonArray();
        for (Trade trade : trades) {
            try {
                tradesJson.add(JsonParser.parseString(trade.toString()));
            } catch (RuntimeException parseFailure) {
                tradesJson.add(trade.toString());
            }
        }
        json.add("trades", tradesJson);
        return GSON.toJson(json);
    }

    @Serial
    private void readObject(ObjectInputStream inputStream) throws IOException, ClassNotFoundException {
        inputStream.defaultReadObject();
        if (startingType == null) {
            throw new InvalidObjectException("startingType must not be null");
        }
        if (matchPolicy == null) {
            throw new InvalidObjectException("matchPolicy must not be null");
        }
        if (positionBook == null) {
            throw new InvalidObjectException("positionBook must not be null");
        }
        if (nextTradeIndex < 0) {
            throw new InvalidObjectException("nextTradeIndex must be >= 0");
        }
        if (nextSequence < 0) {
            throw new InvalidObjectException("nextSequence must be >= 0");
        }
        lock = new ReentrantReadWriteLock();
        transactionCostModel = defaultCostModel(transactionCostModel);
        holdingCostModel = defaultCostModel(holdingCostModel);
        positionBook.rehydrateCostModels(transactionCostModel, holdingCostModel);
        tradesCache = null;
        tradesCacheVersion = -1L;
        modificationCount = 0L;
        closedPositionsCache = null;
        closedPositionsCacheVersion = -1L;
        numFactory = null;
    }

    /**
     * Rehydrates transient cost models after deserialization.
     *
     * @param holdingCostModel holding cost model, null defaults to
     *                         {@link ZeroCostModel}
     * @since 0.22.4
     */
    public void rehydrate(CostModel holdingCostModel) {
        rehydrate(transactionCostModel, holdingCostModel);
    }

    /**
     * Rehydrates transient cost models after deserialization.
     *
     * @param transactionCostModel transaction cost model, null defaults to
     *                             {@link ZeroCostModel}
     * @param holdingCostModel     holding cost model, null defaults to
     *                             {@link ZeroCostModel}
     * @since 0.22.4
     */
    public void rehydrate(CostModel transactionCostModel, CostModel holdingCostModel) {
        CostModel resolvedTransaction = defaultCostModel(transactionCostModel);
        CostModel resolvedHolding = defaultCostModel(holdingCostModel);
        this.transactionCostModel = resolvedTransaction;
        this.holdingCostModel = resolvedHolding;
        positionBook.rehydrateCostModels(resolvedTransaction, resolvedHolding);
        closedPositionsCache = null;
        closedPositionsCacheVersion = -1L;
    }

    private static Instant resolveExecutionTime(Instant fillTime, Instant fallbackTime) {
        if (fillTime != null) {
            return fillTime;
        }
        return fallbackTime;
    }

    private static Trade recordedTrade(int index, Instant time, Num pricePerAsset, Num amount, Num fee,
            ExecutionSide side, String orderId, String correlationId) {
        Num normalizedFee = fee == null ? pricePerAsset.getNumFactory().zero() : fee;
        if (time != null) {
            return new BaseTrade(index, time, pricePerAsset, amount, normalizedFee, side, orderId, correlationId);
        }
        if (pricePerAsset.isNaN()) {
            return new BaseTrade(index, side.toTradeType(), pricePerAsset, amount, RecordedTradeCostModel.INSTANCE);
        }
        return Trade.fromFills(side.toTradeType(),
                List.of(new TradeFill(index, null, pricePerAsset, amount, normalizedFee, side, orderId, correlationId)),
                RecordedTradeCostModel.INSTANCE);
    }

    private static String chooseValue(String preferred, String fallback) {
        if (preferred != null) {
            return preferred;
        }
        return fallback;
    }

    private static void validateFill(Trade trade) {
        Num amount = trade.getAmount();
        if (amount == null || amount.isNaN() || amount.isZero() || amount.isNegative()) {
            throw new IllegalArgumentException("Fill amount must be positive");
        }
        Num price = trade.getPricePerAsset();
        if (price == null) {
            throw new IllegalArgumentException("Fill price must be set");
        }
        if (trade.getType() == null) {
            throw new IllegalArgumentException("Fill type must be set");
        }
    }

    private Num normalizeRecordedAmount(Num amount, Num reference) {
        if (amount != null && !amount.isNaN()) {
            if (amount.isNegative()) {
                throw new IllegalArgumentException("amount must be positive");
            }
            return amount;
        }
        return reference.getNumFactory().one();
    }

    private Num normalizeSyntheticAmount(Num amount) {
        if (amount != null && !amount.isNaN()) {
            // Synthetic enter/exit APIs carry direction in the trade type, so signed
            // quantities are normalized to their absolute magnitudes.
            return amount.isNegative() ? amount.abs() : amount;
        }
        return defaultNumFactory().one();
    }

    private Num normalizeFee(Num fee, Num reference) {
        if (fee != null && !fee.isNaN()) {
            return fee;
        }
        return reference.getNumFactory().zero();
    }

    private NumFactory defaultNumFactory() {
        if (numFactory != null) {
            return numFactory;
        }
        return DoubleNumFactory.getInstance();
    }

    private static Num feeOf(Trade trade) {
        Num fee = trade.getCost();
        if (fee != null && !fee.isNaN()) {
            return fee;
        }
        return trade.getPricePerAsset().getNumFactory().zero();
    }

    private static ExecutionSide sideOf(TradeType tradeType) {
        if (tradeType == TradeType.BUY) {
            return ExecutionSide.BUY;
        }
        return ExecutionSide.SELL;
    }

    private static CostModel defaultCostModel(CostModel costModel) {
        return costModel == null ? new ZeroCostModel() : costModel;
    }

    private static TradeType validateTrades(Trade... trades) {
        if (trades == null || trades.length == 0) {
            throw new IllegalArgumentException("At least one trade is required");
        }
        Objects.requireNonNull(trades[0], "trade[0]");
        Objects.requireNonNull(trades[0].getType(), "trade[0].type");
        return trades[0].getType();
    }

    private static Trade entryOf(Position position) {
        Objects.requireNonNull(position, "position must not be null");
        Trade entry = position.getEntry();
        if (entry == null) {
            throw new IllegalArgumentException("Position entry must not be null");
        }
        return entry;
    }

    private static Stream<Trade> tradesOf(Position position) {
        Trade entry = entryOf(position);
        Trade exit = position.getExit();
        if (exit == null) {
            return Stream.of(entry);
        }
        return Stream.of(entry, exit);
    }

    private static Trade[] positionToTrades(Position position) {
        return tradesOf(position).toArray(Trade[]::new);
    }

    private record RecordConfig(TradeType startingType, ExecutionMatchPolicy matchPolicy,
            CostModel transactionCostModel, CostModel holdingCostModel, PositionBook positionBook, Integer startIndex,
            Integer endIndex, int nextTradeIndex, long modificationCount, Num totalFees, NumFactory numFactory,
            long nextSequence) {
    }

    private record IndexedHoldingCost(int index, Num cost) implements Serializable {
    }

    private record HoldingCostUpdate(int position, boolean replace, IndexedHoldingCost entry) {
    }

    private static IndexedHoldingCost combineHoldingCosts(IndexedHoldingCost existing, Num cost) {
        Num combined = existing.cost().plus(cost);
        if (!Num.isFinite(combined)) {
            throw new IllegalArgumentException("combined holding cost must be finite");
        }
        return new IndexedHoldingCost(existing.index(), combined);
    }

    private static HoldingCostUpdate prepareHoldingCost(List<IndexedHoldingCost> costs, int index, Num cost) {
        int lastIndex = costs.size() - 1;
        if (lastIndex < 0 || costs.get(lastIndex).index() < index) {
            return new HoldingCostUpdate(lastIndex + 1, false, new IndexedHoldingCost(index, cost));
        }
        int position = lastIndex;
        if (costs.get(lastIndex).index() > index) {
            position = 0;
            while (costs.get(position).index() < index) {
                position++;
            }
        }
        IndexedHoldingCost existing = costs.get(position);
        if (existing.index() == index) {
            return new HoldingCostUpdate(position, true, combineHoldingCosts(existing, cost));
        }
        return new HoldingCostUpdate(position, false, new IndexedHoldingCost(index, cost));
    }

    private static List<IndexedHoldingCost> addHoldingCost(List<IndexedHoldingCost> costs, int index, Num cost) {
        return addHoldingCost(costs, prepareHoldingCost(costs, index, cost));
    }

    private static List<IndexedHoldingCost> addHoldingCost(List<IndexedHoldingCost> costs, HoldingCostUpdate update) {
        List<IndexedHoldingCost> result = costs.isEmpty() ? new ArrayList<>() : costs;
        if (update.replace()) {
            result.set(update.position(), update.entry());
        } else {
            result.add(update.position(), update.entry());
        }
        return result;
    }

    private static List<IndexedHoldingCost> mergeHoldingCosts(List<IndexedHoldingCost> first,
            List<IndexedHoldingCost> second) {
        if (first.isEmpty() && second.isEmpty()) {
            return List.of();
        }
        List<IndexedHoldingCost> merged = new ArrayList<>(first.size() + second.size());
        int left = 0;
        int right = 0;
        while (left < first.size() && right < second.size()) {
            IndexedHoldingCost a = first.get(left);
            IndexedHoldingCost b = second.get(right);
            if (a.index() < b.index()) {
                merged.add(a);
                left++;
            } else if (a.index() > b.index()) {
                merged.add(b);
                right++;
            } else {
                merged.add(new IndexedHoldingCost(a.index(), a.cost().plus(b.cost())));
                left++;
                right++;
            }
        }
        merged.addAll(first.subList(left, first.size()));
        merged.addAll(second.subList(right, second.size()));
        return merged;
    }

    private static CostModel holdingCostModel(CostModel modeled, List<IndexedHoldingCost> costs) {
        return costs.isEmpty() ? modeled : new RecordedHoldingCostModel(modeled, List.copyOf(costs));
    }

    static final class RecordedHoldingCostModel implements CostModel, Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private final transient CostModel modeled;
        private final List<IndexedHoldingCost> costs;

        private RecordedHoldingCostModel(CostModel modeled, List<IndexedHoldingCost> costs) {
            this.modeled = modeled;
            this.costs = costs;
        }

        @Serial
        private Object readResolve() throws InvalidObjectException {
            if (costs == null) {
                throw new InvalidObjectException("Recorded holding costs are required");
            }
            int previousIndex = -1;
            for (IndexedHoldingCost cost : costs) {
                if (cost == null || cost.index() <= previousIndex || cost.cost() == null
                        || !Num.isFinite(cost.cost())) {
                    throw new InvalidObjectException("Recorded holding costs must be finite and ordered by index");
                }
                previousIndex = cost.index();
            }
            return new RecordedHoldingCostModel(new ZeroCostModel(), List.copyOf(costs));
        }

        @Override
        public Num calculate(Position position, int finalIndex) {
            int visible = 0;
            while (visible < costs.size() && costs.get(visible).index() <= finalIndex) {
                visible++;
            }
            return plusCosts(modeled.calculate(position, finalIndex), 0, visible);
        }

        /**
         * Folds the recorded costs into each modeled cost exactly as
         * {@link #calculate(Position, int)} does, one settlement at a time in index
         * order. Adding a running total instead would disagree with the scalar overload
         * at finite precision, where addition is not associative. When the modeled cost
         * of an index is the same as that of the previous index, the fold of the
         * previous index is continued with the newly visible settlements, which is the
         * same sequence of additions, so a constant modeled cost (such as
         * {@link ZeroCostModel}) stays linear in the range length.
         */
        @Override
        public Num[] calculate(Position position, int firstIndex, int finalIndex) {
            Num[] result = modeled.calculate(position, firstIndex, finalIndex);
            Num previousModeled = null;
            Num previousFolded = null;
            int previousVisible = 0;
            int visible = 0;
            for (int offset = 0; offset < result.length; offset++) {
                int index = firstIndex + offset;
                while (visible < costs.size() && costs.get(visible).index() <= index) {
                    visible++;
                }
                Num current = result[offset];
                Num folded = previousModeled != null && sameModeledCost(previousModeled, current)
                        ? plusCosts(previousFolded, previousVisible, visible)
                        : plusCosts(current, 0, visible);
                previousModeled = current;
                previousFolded = folded;
                previousVisible = visible;
                result[offset] = folded;
            }
            return result;
        }

        private Num plusCosts(Num result, int from, int to) {
            for (int i = from; i < to; i++) {
                result = result.plus(costs.get(i).cost());
            }
            return result;
        }

        /**
         * Whether a fold that started from {@code previous} is the same sequence of
         * additions as one starting from {@code current}: the same representation
         * (scale included) and, for decimals, the same {@link MathContext}.
         */
        private static boolean sameModeledCost(Num previous, Num current) {
            if (previous == current) {
                return true;
            }
            if (current == null || previous.getClass() != current.getClass()
                    || !Objects.equals(previous.getDelegate(), current.getDelegate())) {
                return false;
            }
            return !(previous instanceof DecimalNum previousDecimal)
                    || previousDecimal.getMathContext().equals(((DecimalNum) current).getMathContext());
        }

        @Override
        public Num calculate(Position position) {
            return plusCosts(modeled.calculate(position), 0, costs.size());
        }

        @Override
        public Num calculate(Num price, Num amount) {
            return modeled.calculate(price, amount);
        }

        @Override
        public boolean equals(CostModel otherModel) {
            return otherModel instanceof RecordedHoldingCostModel other && modeled.equals(other.modeled)
                    && costs.equals(other.costs);
        }
    }

    /**
     * Internal lot-matching ledger for fill-aware trading records.
     */
    private static final class PositionBook implements Serializable {

        @Serial
        private static final long serialVersionUID = -6897162194206253952L;

        private final TradeType startingType;
        private final ExecutionMatchPolicy matchPolicy;
        private transient CostModel transactionCostModel;
        private transient CostModel holdingCostModel;
        private final Deque<PositionLot> openLots;
        private final List<ClosedPosition> closedPositions;

        private PositionBook(TradeType startingType, ExecutionMatchPolicy matchPolicy, CostModel transactionCostModel,
                CostModel holdingCostModel) {
            Objects.requireNonNull(startingType, "startingType");
            Objects.requireNonNull(matchPolicy, "matchPolicy");
            Objects.requireNonNull(transactionCostModel, "transactionCostModel");
            Objects.requireNonNull(holdingCostModel, "holdingCostModel");
            this.startingType = startingType;
            this.matchPolicy = matchPolicy;
            this.transactionCostModel = transactionCostModel;
            this.holdingCostModel = holdingCostModel;
            this.openLots = new ArrayDeque<>();
            this.closedPositions = new ArrayList<>();
        }

        private void recordEntry(int index, Trade trade, long sequence) {
            if (trade == null) {
                throw new IllegalArgumentException("trade must not be null");
            }
            if (trade.getAmount() == null || !trade.getAmount().isPositive()) {
                throw new IllegalArgumentException("trade amount must be positive");
            }
            if (trade.getPricePerAsset() == null) {
                throw new IllegalArgumentException("trade price must be set");
            }
            if (trade.getType() == null) {
                throw new IllegalArgumentException("trade type must be set");
            }
            if (matchPolicy == ExecutionMatchPolicy.AVG_COST) {
                normalizeAvgCostLots();
            }
            PositionLot lot = new PositionLot(index, timeOf(trade), trade.getPricePerAsset(), sideOf(trade.getType()),
                    trade.getAmount(), feeOf(trade), trade.getOrderId(), trade.getCorrelationId(), sequence);
            if (matchPolicy == ExecutionMatchPolicy.AVG_COST && !openLots.isEmpty()) {
                PositionLot merged = openLots.removeFirst().merge(lot);
                openLots.addFirst(merged);
                return;
            }
            openLots.addLast(lot);
        }

        private List<Position> recordExit(int index, Trade trade, long sequence) {
            if (trade == null) {
                throw new IllegalArgumentException("trade must not be null");
            }
            if (trade.getAmount() == null || !trade.getAmount().isPositive()) {
                throw new IllegalArgumentException("trade amount must be positive");
            }
            if (trade.getPricePerAsset() == null) {
                throw new IllegalArgumentException("trade price must be set");
            }
            if (trade.getType() == null) {
                throw new IllegalArgumentException("trade type must be set");
            }
            if (matchPolicy == ExecutionMatchPolicy.AVG_COST) {
                normalizeAvgCostLots();
            }
            Num remaining = trade.getAmount();
            Num remainingFee = feeOf(trade);
            // Work out the close of every lot before changing any of them, so an exit
            // that fails part way (for example on a share that cannot be represented)
            // leaves the lots and the closed positions as they were.
            Iterator<PositionLot> lots = lotsToClose(trade);
            List<LotClose> closes = new ArrayList<>();
            while (remaining.isPositive()) {
                if (!lots.hasNext()) {
                    throw new IllegalStateException("No open lots to close");
                }
                PositionLot lot = lots.next();
                Num lotAmount = lot.amount();
                if (matchPolicy == ExecutionMatchPolicy.SPECIFIC_ID && remaining.isGreaterThan(lotAmount)) {
                    throw new IllegalStateException("Exit amount exceeds matched lot amount");
                }
                Num closeAmount = remaining.isGreaterThan(lotAmount) ? lotAmount : remaining;
                Num exitFeePortion = remainingFee.isZero() ? remainingFee
                        : proportionalShare(remainingFee, closeAmount, remaining);
                closes.add(planClose(lot, trade, index, closeAmount, exitFeePortion, sequence));
                remaining = remaining.minus(closeAmount);
                remainingFee = remainingFee.minus(exitFeePortion);
            }
            List<Position> closed = new ArrayList<>(closes.size());
            for (LotClose close : closes) {
                close.apply(openLots);
                closed.add(close.closedPosition().position());
                closedPositions.add(close.closedPosition());
            }
            return List.copyOf(closed);
        }

        /**
         * Returns the open lots in the order an exit closes them, without changing
         * them.
         */
        private Iterator<PositionLot> lotsToClose(Trade trade) {
            if (openLots.isEmpty()) {
                return openLots.iterator();
            }
            if (matchPolicy == ExecutionMatchPolicy.LIFO) {
                return openLots.descendingIterator();
            }
            if (matchPolicy == ExecutionMatchPolicy.SPECIFIC_ID) {
                return List.of(matchSpecificLot(trade)).iterator();
            }
            return openLots.iterator();
        }

        private boolean hasOpenLots() {
            return !openLots.isEmpty();
        }

        private void validateExitIndex(int index) {
            for (PositionLot lot : openLots) {
                if (!lot.holdingCosts.isEmpty() && index < lot.holdingCosts.getLast().index()) {
                    throw new IllegalArgumentException("Exit index precedes a recorded holding cost");
                }
            }
        }

        private void recordHoldingCost(int index, Num cost) {
            if (openLots.isEmpty()) {
                throw new IllegalStateException("No open lots to charge");
            }
            for (PositionLot lot : openLots) {
                if (!lot.amount().getNumFactory().produces(cost)) {
                    throw new IllegalArgumentException("cost must use the open lot's numeric type");
                }
                if (index < lot.entryIndex()) {
                    throw new IllegalArgumentException("Settlement index precedes an open lot's entry");
                }
            }
            List<Num> exactShares = cost instanceof DecimalNum decimalCost && openLots.size() > 1
                    ? exactDecimalHoldingCostShares(decimalCost)
                    : List.of();
            Num totalAmount = cost.getNumFactory().zero();
            if (exactShares.isEmpty()) {
                for (PositionLot lot : openLots) {
                    totalAmount = totalAmount.plus(lot.amount());
                }
            }
            if (!Num.isFinite(totalAmount)) {
                throw new IllegalArgumentException("total open amount must be finite");
            }
            if (openLots.size() == 1) {
                PositionLot lot = openLots.getFirst();
                lot.holdingCosts = addHoldingCost(lot.holdingCosts, index, cost);
                return;
            }
            Num remainingCost = cost;
            int remainingLots = openLots.size();
            List<HoldingCostUpdate> updates = new ArrayList<>(remainingLots);
            for (PositionLot lot : openLots) {
                remainingLots--;
                Num share = exactShares.isEmpty()
                        ? (remainingLots == 0 ? remainingCost : lot.amount().dividedBy(totalAmount).multipliedBy(cost))
                        : exactShares.get(updates.size());
                if (!Num.isFinite(share)) {
                    throw new IllegalArgumentException("holding cost share must be finite");
                }
                updates.add(prepareHoldingCost(lot.holdingCosts, index, share));
                if (exactShares.isEmpty() && remainingLots > 0) {
                    remainingCost = remainingCost.minus(share);
                }
            }
            int updateIndex = 0;
            for (PositionLot lot : openLots) {
                lot.holdingCosts = addHoldingCost(lot.holdingCosts, updates.get(updateIndex++));
            }
        }

        /**
         * Try an entirely exact decimal allocation before applying the existing rounded
         * allocation. Keep the legacy output contexts, including the residual context,
         * but require every share and the signed settlement to fit without rounding. No
         * lot state is changed on either path until all updates validate.
         */
        private List<Num> exactDecimalHoldingCostShares(DecimalNum cost) {
            try {
                MathContext costContext = cost.getMathContext();
                Num remaining = exactValue(narrowExactly(cost, costContext));
                Num totalContextZero = cost.getNumFactory().zero();
                long minExponent = Long.MAX_VALUE;
                long maxExponent = Long.MIN_VALUE;
                for (PositionLot lot : openLots) {
                    DecimalNum amount = (DecimalNum) lot.amount();
                    totalContextZero = totalContextZero.plus(contextZero(amount));
                    BigDecimal value = amount.bigDecimalValue();
                    long exponent = (long) value.precision() - value.scale() - 1;
                    minExponent = Math.min(minExponent, exponent);
                    maxExponent = Math.max(maxExponent, exponent);
                }
                // A gap wider than the share precision plus the lot-count digits between
                // two magnitude groups cannot conserve a representable total: the smaller
                // shares sum to less than one unit of the larger shares' precision. Avoid
                // expanding a compact decimal with a huge exponent gap in that case.
                MathContext totalContext = ((DecimalNum) totalContextZero).getMathContext();
                if (totalContext.getPrecision() > 0) {
                    long precision = Math.max(totalContext.getPrecision(), remaining.bigDecimalValue().precision());
                    long gap = precision + Integer.toString(openLots.size()).length() + 1;
                    if (maxExponent - minExponent > (openLots.size() - 1L) * gap) {
                        return List.of();
                    }
                }
                Iterator<PositionLot> lots = openLots.iterator();
                Num total = exactValue(lots.next().amount());
                while (lots.hasNext()) {
                    total = total.plus(exactValue(lots.next().amount()));
                }
                Num settlement = remaining;
                Num remainingContextZero = contextZero(cost);
                List<Num> shares = new ArrayList<>(openLots.size());
                for (PositionLot lot : openLots) {
                    if (shares.size() == openLots.size() - 1) {
                        shares.add(narrowExactly(remaining, ((DecimalNum) remainingContextZero).getMathContext()));
                        break;
                    }
                    DecimalNum amount = (DecimalNum) lot.amount();
                    Num shareContextZero = contextZero(amount).plus(totalContextZero);
                    MathContext shareContext = ((DecimalNum) shareContextZero).getMathContext();
                    MathContext divisionContext = exactContext(shareContext);
                    Num numerator = settlement.multipliedBy(exactValue(amount));
                    Num share = DecimalNum.valueOf(numerator.bigDecimalValue(), divisionContext)
                            .dividedBy(DecimalNum.valueOf(total.bigDecimalValue(), divisionContext));
                    shares.add(DecimalNum.valueOf(share.bigDecimalValue(), shareContext));
                    remaining = remaining.minus(exactValue(share));
                    remainingContextZero = remainingContextZero.plus(shareContextZero);
                }
                return shares;
            } catch (ArithmeticException unrepresentable) {
                // A nonterminating or out-of-precision allocation uses the original
                // rounding path, with no partially applied exact shares.
                return List.of();
            }
        }

        private static MathContext exactContext(MathContext context) {
            return new MathContext(context.getPrecision(), RoundingMode.UNNECESSARY);
        }

        private static Num contextZero(DecimalNum reference) {
            // Use normal Num arithmetic on these zero values to select precisely the
            // same result contexts as the original allocation without rounding data.
            return DecimalNum.valueOf(BigDecimal.ZERO, reference.getMathContext());
        }

        private static Num exactValue(Num value) {
            return DecimalNum.valueOf(value.bigDecimalValue().stripTrailingZeros(), MathContext.UNLIMITED);
        }

        private static Num narrowExactly(Num value, MathContext context) {
            MathContext exact = exactContext(context);
            Num checked = DecimalNum.valueOf(value.bigDecimalValue(), exact).multipliedBy(DecimalNum.valueOf(1, exact));
            return DecimalNum.valueOf(checked.bigDecimalValue(), context);
        }

        private List<SequencedTrade> openEntryTradesWithSequence() {
            List<SequencedTrade> trades = new ArrayList<>(openLots.size());
            for (PositionLot lot : openLots) {
                Trade entry = recordedTrade(lot.entryIndex(), lot.entryTime(), lot.entryPrice(), lot.amount(),
                        lot.fee(), lot.side(), lot.orderId(), lot.correlationId());
                trades.add(new SequencedTrade(entry, lot.entrySequence()));
            }
            return List.copyOf(trades);
        }

        private List<Position> closedPositions() {
            return closedPositions.stream().map(ClosedPosition::position).toList();
        }

        private List<Position> openPositions() {
            List<Position> positions = new ArrayList<>();
            for (PositionLot lot : openLots) {
                Trade entry = recordedTrade(lot.entryIndex(), lot.entryTime(), lot.entryPrice(), lot.amount(),
                        lot.fee(), lot.side(), lot.orderId(), lot.correlationId());
                positions.add(new Position(entry, RecordedTradeCostModel.INSTANCE,
                        holdingCostModel(holdingCostModel, lot.holdingCosts)));
            }
            return positions;
        }

        private Position netOpenPosition() {
            if (openLots.isEmpty()) {
                return null;
            }
            Num totalAmount = null;
            Num totalCost = null;
            Num totalFees = null;
            Instant earliest = null;
            boolean hasUnknownEntryTime = false;
            ExecutionSide side = null;
            int entryIndex = Integer.MAX_VALUE;
            List<IndexedHoldingCost> holdingCosts = List.of();
            for (PositionLot lot : openLots) {
                Num lotCost = lot.entryPrice().multipliedBy(lot.amount());
                totalAmount = totalAmount == null ? lot.amount() : totalAmount.plus(lot.amount());
                totalCost = totalCost == null ? lotCost : totalCost.plus(lotCost);
                totalFees = totalFees == null ? lot.fee() : totalFees.plus(lot.fee());
                if (!lot.holdingCosts.isEmpty()) {
                    holdingCosts = holdingCosts.isEmpty() ? lot.holdingCosts
                            : mergeHoldingCosts(holdingCosts, lot.holdingCosts);
                }
                if (lot.entryTime() == null) {
                    hasUnknownEntryTime = true;
                } else if (!hasUnknownEntryTime && (earliest == null || lot.entryTime().isBefore(earliest))) {
                    earliest = lot.entryTime();
                }
                entryIndex = Math.min(entryIndex, lot.entryIndex());
                if (side == null) {
                    side = lot.side();
                } else if (side != lot.side()) {
                    throw new IllegalStateException("Open lots contain mixed entry sides");
                }
            }
            Num average = totalAmount == null || totalAmount.isZero() ? totalCost : totalCost.dividedBy(totalAmount);
            Num fee = totalFees == null ? totalCost.getNumFactory().zero() : totalFees;
            Trade entry = recordedTrade(entryIndex == Integer.MAX_VALUE ? 0 : entryIndex,
                    hasUnknownEntryTime ? null : earliest, average, totalAmount, fee, side, null, null);
            return new Position(entry, RecordedTradeCostModel.INSTANCE,
                    holdingCostModel(holdingCostModel, holdingCosts));
        }

        private PositionLot matchSpecificLot(Trade trade) {
            String correlationId = trade.getCorrelationId();
            String key = correlationId != null && !correlationId.isBlank() ? correlationId : trade.getOrderId();
            if (key == null || key.isBlank()) {
                throw new IllegalStateException("Specific-id matching requires correlationId or orderId");
            }
            for (PositionLot lot : openLots) {
                if (key.equals(lot.correlationId()) || key.equals(lot.orderId())) {
                    return lot;
                }
            }
            throw new IllegalStateException("No open lot matches " + key);
        }

        private void normalizeAvgCostLots() {
            if (openLots.size() <= 1) {
                return;
            }
            PositionLot merged = null;
            while (!openLots.isEmpty()) {
                PositionLot lot = openLots.removeFirst();
                merged = merged == null ? lot : merged.merge(lot);
            }
            if (merged != null) {
                openLots.addFirst(merged);
            }
        }

        private LotClose planClose(PositionLot lot, Trade trade, int index, Num closeAmount, Num exitFeePortion,
                long exitSequence) {
            Num lotAmount = lot.amount();
            Num entryFeePortion = lot.fee().isZero() ? lot.fee() : proportionalShare(lot.fee(), closeAmount, lotAmount);
            boolean closesLot = closeAmount.isEqual(lotAmount);
            List<IndexedHoldingCost> closedCosts;
            List<IndexedHoldingCost> retainedCosts;
            if (closesLot || lot.holdingCosts.isEmpty()) {
                closedCosts = List.copyOf(lot.holdingCosts);
                retainedCosts = closesLot ? List.of() : lot.holdingCosts;
            } else {
                closedCosts = new ArrayList<>(lot.holdingCosts.size());
                retainedCosts = new ArrayList<>(lot.holdingCosts.size());
                lot.splitHoldingCosts(closeAmount, closedCosts, retainedCosts);
                closedCosts = List.copyOf(closedCosts);
            }
            Trade entry = recordedTrade(lot.entryIndex(), lot.entryTime(), lot.entryPrice(), closeAmount,
                    entryFeePortion, lot.side(), lot.orderId(), lot.correlationId());
            Trade exit = recordedTrade(index, timeOf(trade), trade.getPricePerAsset(), closeAmount, exitFeePortion,
                    sideOf(trade.getType()), trade.getOrderId(), trade.getCorrelationId());
            ClosedPosition closedPosition = new ClosedPosition(
                    new Position(entry, exit, RecordedTradeCostModel.INSTANCE,
                            holdingCostModel(holdingCostModel, closedCosts)),
                    lot.entrySequence(), exitSequence, closedCosts);
            Num retainedAmount = closesLot ? null : lotAmount.minus(closeAmount);
            Num retainedFee = closesLot ? null : lot.fee().minus(entryFeePortion);
            return new LotClose(lot, closesLot, retainedAmount, retainedFee, retainedCosts, closedPosition);
        }

        /**
         * The close of one lot, worked out before any lot is changed, so applying it
         * only removes the lot or assigns what it retains.
         */
        private record LotClose(PositionLot lot, boolean closesLot, Num retainedAmount, Num retainedFee,
                List<IndexedHoldingCost> retainedCosts, ClosedPosition closedPosition) {

            private void apply(Deque<PositionLot> openLots) {
                if (closesLot) {
                    openLots.remove(lot);
                } else {
                    lot.amount = retainedAmount;
                    lot.fee = retainedFee;
                    lot.holdingCosts = retainedCosts;
                }
            }
        }

        /**
         * Returns {@code value * part / whole}. When both amounts ({@code part} and
         * {@code whole}) are {@link DecimalNum}s with unlimited precision, the share is
         * computed without rounding and must fit the context that the plain arithmetic
         * would give the result; otherwise an {@link ArithmeticException} is thrown.
         * Any other combination keeps the plain, rounding arithmetic. A value such as a
         * 2-digit fee of 84 then splits into 56 and 28 over 2 of 3 units, where
         * multiplying first in the 2-digit context would round 168 to 170.
         */
        private static Num proportionalShare(Num value, Num part, Num whole) {
            if (!hasUnlimitedPrecision(part) || !hasUnlimitedPrecision(whole) || !(value instanceof DecimalNum)) {
                return value.multipliedBy(part).dividedBy(whole);
            }
            BigDecimal exact = value.bigDecimalValue().multiply(part.bigDecimalValue()).divide(whole.bigDecimalValue());
            Num resultContextZero = contextZero((DecimalNum) value).plus(contextZero((DecimalNum) part))
                    .plus(contextZero((DecimalNum) whole));
            return narrowExactly(DecimalNum.valueOf(exact, MathContext.UNLIMITED),
                    ((DecimalNum) resultContextZero).getMathContext());
        }

        private static boolean hasUnlimitedPrecision(Num value) {
            return value instanceof DecimalNum decimal && decimal.getMathContext().getPrecision() == 0;
        }

        private static Num feeOf(Trade trade) {
            Num cost = trade.getCost();
            if (cost != null && !cost.isNaN()) {
                return cost;
            }
            Num price = trade.getPricePerAsset();
            if (price != null && !price.isNaN()) {
                return price.getNumFactory().zero();
            }
            Num amount = trade.getAmount();
            if (amount != null && !amount.isNaN()) {
                return amount.getNumFactory().zero();
            }
            return DoubleNumFactory.getInstance().zero();
        }

        private static Instant timeOf(Trade trade) {
            return trade.getTime();
        }

        private static ExecutionSide sideOf(TradeType tradeType) {
            Objects.requireNonNull(tradeType, "tradeType");
            if (tradeType == TradeType.BUY) {
                return ExecutionSide.BUY;
            }
            if (tradeType == TradeType.SELL) {
                return ExecutionSide.SELL;
            }
            throw new IllegalArgumentException("Unsupported trade type: " + tradeType);
        }

        private List<ClosedPosition> closedPositionsWithSequence() {
            return List.copyOf(closedPositions);
        }

        private void rehydrateCostModels(CostModel transactionCostModel, CostModel holdingCostModel) {
            this.transactionCostModel = transactionCostModel == null ? RecordedTradeCostModel.INSTANCE
                    : transactionCostModel;
            this.holdingCostModel = holdingCostModel == null ? new ZeroCostModel() : holdingCostModel;
            for (int i = 0; i < closedPositions.size(); i++) {
                ClosedPosition closed = closedPositions.get(i);
                Position position = closed.position();
                Position rehydrated = rehydratePosition(position, this.transactionCostModel,
                        holdingCostModel(this.holdingCostModel, closed.holdingCosts()));
                closedPositions.set(i, new ClosedPosition(rehydrated, closed.entrySequence(), closed.exitSequence(),
                        closed.holdingCosts()));
            }
        }

        private record ClosedPosition(Position position, long entrySequence, long exitSequence,
                List<IndexedHoldingCost> holdingCosts) implements Serializable {
            private ClosedPosition {
                holdingCosts = holdingCosts == null ? List.of() : List.copyOf(holdingCosts);
            }
        }

        private static final class PositionLot implements Serializable {

            @Serial
            private static final long serialVersionUID = -2333496329345071348L;

            private final int entryIndex;
            private final long entrySequence;
            private final Instant entryTime;
            private final Num entryPrice;
            private final ExecutionSide side;
            private Num amount;
            private Num fee;
            private final String orderId;
            private final String correlationId;
            private List<IndexedHoldingCost> holdingCosts = List.of();

            private PositionLot(int entryIndex, Instant entryTime, Num entryPrice, ExecutionSide side, Num amount,
                    Num fee, String orderId, String correlationId, long entrySequence) {
                Objects.requireNonNull(entryPrice, "entryPrice");
                Objects.requireNonNull(side, "side");
                Objects.requireNonNull(amount, "amount");
                Objects.requireNonNull(fee, "fee");
                this.entryIndex = entryIndex;
                this.entrySequence = entrySequence;
                this.entryTime = entryTime;
                this.entryPrice = entryPrice;
                this.side = side;
                this.amount = amount;
                this.fee = fee;
                this.orderId = orderId;
                this.correlationId = correlationId;
            }

            private int entryIndex() {
                return entryIndex;
            }

            private long entrySequence() {
                return entrySequence;
            }

            private Instant entryTime() {
                return entryTime;
            }

            private Num entryPrice() {
                return entryPrice;
            }

            private ExecutionSide side() {
                return side;
            }

            private Num amount() {
                return amount;
            }

            private Num fee() {
                return fee;
            }

            private String orderId() {
                return orderId;
            }

            private String correlationId() {
                return correlationId;
            }

            /**
             * Splits the holding costs of this lot between the {@code closeAmount} that is
             * closed and the rest, without changing the lot.
             */
            private void splitHoldingCosts(Num closeAmount, List<IndexedHoldingCost> closed,
                    List<IndexedHoldingCost> retained) {
                boolean exactAmounts = hasUnlimitedPrecision(closeAmount) && hasUnlimitedPrecision(amount);
                Num closedFraction = null;
                for (IndexedHoldingCost cost : holdingCosts) {
                    Num share;
                    if (exactAmounts) {
                        share = proportionalShare(cost.cost(), closeAmount, amount);
                    } else {
                        if (closedFraction == null) {
                            closedFraction = closeAmount.dividedBy(amount);
                        }
                        share = cost.cost().multipliedBy(closedFraction);
                    }
                    closed.add(new IndexedHoldingCost(cost.index(), share));
                    retained.add(new IndexedHoldingCost(cost.index(), cost.cost().minus(share)));
                }
            }

            private PositionLot merge(PositionLot other) {
                if (side != other.side) {
                    throw new IllegalArgumentException("cannot merge lots with different sides");
                }
                Num totalAmount = amount.plus(other.amount);
                Num totalCost = entryPrice.multipliedBy(amount).plus(other.entryPrice.multipliedBy(other.amount));
                Num mergedPrice = totalCost.dividedBy(totalAmount);
                Num mergedFee = fee.plus(other.fee);
                int mergedIndex = Math.min(entryIndex, other.entryIndex);
                Instant mergedTime;
                if (entryTime == null || other.entryTime == null) {
                    mergedTime = null;
                } else {
                    mergedTime = entryTime.isBefore(other.entryTime) ? entryTime : other.entryTime;
                }
                long mergedSequence = Math.min(entrySequence, other.entrySequence);
                PositionLot merged = new PositionLot(mergedIndex, mergedTime, mergedPrice, side, totalAmount, mergedFee,
                        null, null, mergedSequence);
                merged.holdingCosts = mergeHoldingCosts(holdingCosts, other.holdingCosts);
                return merged;
            }

            @Serial
            private Object readResolve() throws InvalidObjectException {
                if (side == null) {
                    throw new InvalidObjectException("PositionLot.side is required");
                }
                if (entryPrice == null) {
                    throw new InvalidObjectException("PositionLot.entryPrice is required");
                }
                if (amount == null) {
                    throw new InvalidObjectException("PositionLot.amount is required");
                }
                if (fee == null) {
                    throw new InvalidObjectException("PositionLot.fee is required");
                }
                if (holdingCosts == null) {
                    holdingCosts = List.of();
                }
                return this;
            }

            @Override
            public String toString() {
                JsonObject json = new JsonObject();
                json.addProperty("entryIndex", entryIndex);
                json.addProperty("entrySequence", entrySequence);
                json.addProperty("entryTime", entryTime == null ? null : entryTime.toString());
                json.addProperty("entryPrice", entryPrice.toString());
                json.addProperty("side", side.name());
                json.addProperty("amount", amount.toString());
                json.addProperty("fee", fee.toString());
                json.addProperty("orderId", orderId);
                json.addProperty("correlationId", correlationId);
                return GSON.toJson(json);
            }
        }

        @Override
        public String toString() {
            JsonObject json = new JsonObject();
            json.addProperty("startingType", startingType == null ? null : startingType.name());
            json.addProperty("matchPolicy", matchPolicy == null ? null : matchPolicy.name());
            json.addProperty("openLotCount", openLots.size());
            json.addProperty("closedPositionCount", closedPositions.size());

            JsonArray openLotsJson = new JsonArray();
            for (PositionLot lot : openLots) {
                openLotsJson.add(JsonParser.parseString(lot.toString()));
            }
            json.add("openLots", openLotsJson);
            return GSON.toJson(json);
        }

        @Serial
        private void readObject(ObjectInputStream inputStream) throws IOException, ClassNotFoundException {
            inputStream.defaultReadObject();
            if (startingType == null) {
                throw new InvalidObjectException("PositionBook.startingType must not be null");
            }
            if (matchPolicy == null) {
                throw new InvalidObjectException("PositionBook.matchPolicy must not be null");
            }
            if (openLots == null) {
                throw new InvalidObjectException("PositionBook.openLots must not be null");
            }
            if (closedPositions == null) {
                throw new InvalidObjectException("PositionBook.closedPositions must not be null");
            }
            if (transactionCostModel == null) {
                transactionCostModel = RecordedTradeCostModel.INSTANCE;
            }
            if (holdingCostModel == null) {
                holdingCostModel = new ZeroCostModel();
            }
        }

        private static Position rehydratePosition(Position position, CostModel transactionCostModel,
                CostModel holdingCostModel) {
            if (position == null || position.getEntry() == null) {
                return position;
            }
            if (position.getExit() == null) {
                return new Position(position.getEntry(), transactionCostModel, holdingCostModel);
            }
            return new Position(position.getEntry(), position.getExit(), transactionCostModel, holdingCostModel);
        }
    }

    private record SequencedTrade(Trade trade, long sequence) {
    }

    private record PlannedTradeFill(int index, Trade trade) {
    }

    static record DebugSnapshot(TradeType startingType, List<Trade> trades, List<Position> closedPositions,
            Position currentPosition, List<Position> openPositions, Position netOpenPosition, Num totalFees) {

        DebugSnapshot {
            Objects.requireNonNull(startingType, "startingType");
            Objects.requireNonNull(totalFees, "totalFees");
            trades = trades == null ? List.of() : List.copyOf(trades);
            closedPositions = closedPositions == null ? List.of() : List.copyOf(closedPositions);
            openPositions = openPositions == null ? List.of() : List.copyOf(openPositions);
        }
    }
}
