import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public final class Simulation {
    public static final class Params {
        public final int ferryCapacity = 20;
        public final int tollBoothsPerSide = 2;
        public final int maxBoardingWaitMs = 1200;

        public final int tollMinMs = 30;
        public final int tollMaxMs = 120;
        public final int boardingMinMs = 25;
        public final int boardingMaxMs = 80;
        public final int unloadingMinMs = 25;
        public final int unloadingMaxMs = 80;
        public final int travelMinMs = 250;
        public final int travelMaxMs = 650;
        public final int destinationWaitMinMs = 200;
        public final int destinationWaitMaxMs = 700;
    }

    public static final class Stats {
        private long startNs;
        private long endNs;

        private final AtomicInteger completedVehicles = new AtomicInteger();
        private final AtomicInteger trips = new AtomicInteger();
        private final AtomicInteger transportedUnits = new AtomicInteger();

        private final ReentrantLock statsLock = new ReentrantLock();
        private long totalWaitingMs = 0;
        private long maxWaitingMs = 0;
        private int waitingSamples = 0;

        public void start() {
            startNs = System.nanoTime();
        }

        public void end() {
            endNs = System.nanoTime();
        }

        public void recordWaitingTime(long waitingMs) {
            statsLock.lock();
            try {
                totalWaitingMs += waitingMs;
                waitingSamples++;
                if (waitingMs > maxWaitingMs) {
                    maxWaitingMs = waitingMs;
                }
            } finally {
                statsLock.unlock();
            }
        }

        public Snapshot snapshot() {
            statsLock.lock();
            try {
                return new Snapshot(
                        startNs,
                        endNs,
                        completedVehicles.get(),
                        trips.get(),
                        transportedUnits.get(),
                        totalWaitingMs,
                        maxWaitingMs,
                        waitingSamples
                );
            } finally {
                statsLock.unlock();
            }
        }
    }

    public record Snapshot(
            long startNs,
            long endNs,
            int completedVehicles,
            int trips,
            int transportedUnits,
            long totalWaitingMs,
            long maxWaitingMs,
            int waitingSamples
    ) {}

    public static final class DeparturePlan {
        public final Side from;
        public final Side to;
        public final List<Vehicle> vehicles;
        public final int load;

        private DeparturePlan(Side from, Side to, List<Vehicle> vehicles, int load) {
            this.from = from;
            this.to = to;
            this.vehicles = vehicles;
            this.load = load;
        }
    }

    private enum FerryState {
        BOARDING,
        TRAVELLING,
        UNLOADING
    }

    private final Params params;
    private final Stats stats = new Stats();
    private final int totalVehicleCount;
    private final long startWallTimeMs;

    private final Semaphore tollA;
    private final Semaphore tollB;

    private final ReentrantLock lock = new ReentrantLock(true);
    private final Condition stateChanged = lock.newCondition();

    private final Deque<Vehicle> queueA = new ArrayDeque<>();
    private final Deque<Vehicle> queueB = new ArrayDeque<>();
    private final List<Vehicle> onboard = new ArrayList<>();

    private Side ferrySide;
    private FerryState ferryState = FerryState.BOARDING;
    private int currentLoad = 0;
    private boolean boardingInProgress = false;
    private long firstBoardingTimeMs = 0;

    public Simulation(Params params, Side ferryStartSide, int totalVehicleCount) {
        this.params = Objects.requireNonNull(params);
        this.ferrySide = Objects.requireNonNull(ferryStartSide);
        this.totalVehicleCount = totalVehicleCount;
        this.startWallTimeMs = System.currentTimeMillis();
        this.tollA = new Semaphore(params.tollBoothsPerSide, true);
        this.tollB = new Semaphore(params.tollBoothsPerSide, true);
    }

    public Params params() {
        return params;
    }

    public Stats stats() {
        return stats;
    }

    public Side initialFerrySide() {
        return ferrySide;
    }

    public long nowMs() {
        return System.currentTimeMillis() - startWallTimeMs;
    }

    public void log(String format, Object... args) {
        String message = String.format(format, args);
        System.out.printf("[Time %d] %s%n", nowMs(), message);
    }

    private Semaphore tollFor(Side side) {
        return side == Side.A ? tollA : tollB;
    }

    private Deque<Vehicle> queueFor(Side side) {
        return side == Side.A ? queueA : queueB;
    }

    private int queueSize(Side side) {
        return queueFor(side).size();
    }

    private boolean allVehiclesCompleted() {
        return stats.completedVehicles.get() == totalVehicleCount;
    }

    private void randomSleep(int minMs, int maxMs) throws InterruptedException {
        int time = ThreadLocalRandom.current().nextInt(minMs, maxMs + 1);
        Thread.sleep(time);
    }

    public void passTollAndJoinQueue(Vehicle vehicle, Side side) throws InterruptedException {
        Semaphore toll = tollFor(side);

        log("%s is waiting for toll on Side %s", vehicle.getName(), side);
        toll.acquire();
        try {
            log("%s entered toll on Side %s", vehicle.getName(), side);
            randomSleep(params.tollMinMs, params.tollMaxMs);
            log("%s exited toll on Side %s", vehicle.getName(), side);
        } finally {
            toll.release();
        }

        lock.lock();
        try {
            vehicle.setQueueEnterTimeMs(nowMs());
            queueFor(side).addLast(vehicle);
            log("%s joined queue on Side %s (queue length = %d)",
                    vehicle.getName(), side, queueSize(side));
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public void boardFerry(Vehicle vehicle, Side side) throws InterruptedException {
        lock.lock();
        try {
            while (true) {
                if (ferryState != FerryState.BOARDING || ferrySide != side || boardingInProgress) {
                    stateChanged.await();
                    continue;
                }

                Deque<Vehicle> queue = queueFor(side);
                if (queue.peekFirst() != vehicle) {
                    stateChanged.await();
                    continue;
                }

                int remainingCapacity = params.ferryCapacity - currentLoad;
                if (vehicle.units() > remainingCapacity) {
                    // FIFO rule: a later vehicle cannot bypass this one.
                    stateChanged.signalAll();
                    stateChanged.await();
                    continue;
                }

                boardingInProgress = true;
                if (currentLoad == 0) {
                    firstBoardingTimeMs = nowMs();
                }

                queue.removeFirst();
                onboard.add(vehicle);
                currentLoad += vehicle.units();

                long waitingMs = Math.max(0, nowMs() - vehicle.queueEnterTimeMs());
                stats.recordWaitingTime(waitingMs);

                log("%s started boarding on Side %s", vehicle.getName(), side);
                break;
            }
        } finally {
            lock.unlock();
        }

        randomSleep(params.boardingMinMs, params.boardingMaxMs);

        lock.lock();
        try {
            log("Ferry loaded %s (current load = %d/%d)",
                    vehicle.getName(), currentLoad, params.ferryCapacity);
            boardingInProgress = false;
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public DeparturePlan waitForDeparturePlan() throws InterruptedException {
        lock.lock();
        try {
            while (true) {
                if (allVehiclesCompleted() && queueA.isEmpty() && queueB.isEmpty()
                        && onboard.isEmpty() && !boardingInProgress) {
                    return null;
                }

                if (ferryState != FerryState.BOARDING || boardingInProgress) {
                    stateChanged.await();
                    continue;
                }

                Deque<Vehicle> currentQueue = queueFor(ferrySide);
                Deque<Vehicle> oppositeQueue = queueFor(ferrySide.opposite());
                Vehicle head = currentQueue.peekFirst();
                int remainingCapacity = params.ferryCapacity - currentLoad;

                boolean ferryFull = currentLoad == params.ferryCapacity;
                boolean firstVehicleCannotFit = head != null && head.units() > remainingCapacity;
                boolean currentSideEmptyButOppositeWaiting = currentLoad == 0
                        && currentQueue.isEmpty()
                        && !oppositeQueue.isEmpty();
                boolean noMoreVehiclesOnThisSide = currentLoad > 0 && currentQueue.isEmpty();
                boolean maxWaitReached = currentLoad > 0
                        && nowMs() - firstBoardingTimeMs >= params.maxBoardingWaitMs;

                if (ferryFull || firstVehicleCannotFit || currentSideEmptyButOppositeWaiting
                        || noMoreVehiclesOnThisSide || maxWaitReached) {
                    List<Vehicle> leavingVehicles = new ArrayList<>(onboard);
                    return new DeparturePlan(
                            ferrySide,
                            ferrySide.opposite(),
                            leavingVehicles,
                            currentLoad
                    );
                }

                if (currentLoad > 0) {
                    long elapsed = nowMs() - firstBoardingTimeMs;
                    long remainingWait = Math.max(1, params.maxBoardingWaitMs - elapsed);
                    stateChanged.await(remainingWait, TimeUnit.MILLISECONDS);
                } else {
                    stateChanged.await();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    public void depart(DeparturePlan plan) {
        lock.lock();
        try {
            ferryState = FerryState.TRAVELLING;
            stats.trips.incrementAndGet();
            stats.transportedUnits.addAndGet(plan.load);
            log("Ferry departed from Side %s to Side %s (load = %d, waitingA = %d, waitingB = %d)",
                    plan.from, plan.to, plan.load, queueA.size(), queueB.size());
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public void arriveAndUnload(DeparturePlan plan) throws InterruptedException {
        lock.lock();
        try {
            ferrySide = plan.to;
            ferryState = FerryState.UNLOADING;
            log("Ferry arrived at Side %s (unloading %d vehicles)", ferrySide, plan.vehicles.size());
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }

        for (Vehicle vehicle : plan.vehicles) {
            randomSleep(params.unloadingMinMs, params.unloadingMaxMs);
            log("%s unloaded on Side %s", vehicle.getName(), plan.to);
            vehicle.signalUnloaded();
        }

        lock.lock();
        try {
            onboard.clear();
            currentLoad = 0;
            firstBoardingTimeMs = 0;
            ferryState = FerryState.BOARDING;
            log("Unloading complete. Boarding opened on Side %s", ferrySide);
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public void markCompleted(Vehicle vehicle) {
        int completed = stats.completedVehicles.incrementAndGet();
        log("%s completed round trip (completed = %d/%d)",
                vehicle.getName(), completed, totalVehicleCount);

        lock.lock();
        try {
            stateChanged.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
