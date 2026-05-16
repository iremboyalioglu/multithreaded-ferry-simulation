import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public final class Vehicle extends Thread {
    public enum Kind {
        CAR(1),
        MINIBUS(2),
        TRUCK(3);

        private final int capacityUnit;

        Kind(int capacityUnit) {
            this.capacityUnit = capacityUnit;
        }

        public int units() {
            return capacityUnit;
        }
    }

    private final Simulation simulation;
    private final Kind kind;
    private final int vehicleNumber;
    private final Side origin;

    private final ReentrantLock arrivalLock = new ReentrantLock();
    private final Condition arrived = arrivalLock.newCondition();
    private boolean arrivedForCurrentLeg = false;

    private long queueEnterTimeMs;

    public Vehicle(Simulation simulation, Kind kind, int vehicleNumber, Side origin) {
        super(kind.name() + "-" + vehicleNumber);
        this.simulation = simulation;
        this.kind = kind;
        this.vehicleNumber = vehicleNumber;
        this.origin = origin;
    }

    public int units() {
        return kind.units();
    }

    public Side origin() {
        return origin;
    }

    public long queueEnterTimeMs() {
        return queueEnterTimeMs;
    }

    public void setQueueEnterTimeMs(long queueEnterTimeMs) {
        this.queueEnterTimeMs = queueEnterTimeMs;
    }

    public void signalUnloaded() {
        arrivalLock.lock();
        try {
            arrivedForCurrentLeg = true;
            arrived.signal();
        } finally {
            arrivalLock.unlock();
        }
    }

    private void waitUntilUnloaded() throws InterruptedException {
        arrivalLock.lock();
        try {
            while (!arrivedForCurrentLeg) {
                arrived.await();
            }
            arrivedForCurrentLeg = false;
        } finally {
            arrivalLock.unlock();
        }
    }

    private void randomSleep(int minMs, int maxMs) throws InterruptedException {
        int time = ThreadLocalRandom.current().nextInt(minMs, maxMs + 1);
        Thread.sleep(time);
    }

    @Override
    public void run() {
        try {
            Side currentSide = origin;
            Side targetSide = origin.opposite();

            // First trip: from origin to the other side.
            simulation.passTollAndJoinQueue(this, currentSide);
            simulation.boardFerry(this, currentSide);
            waitUntilUnloaded();

            randomSleep(simulation.params().destinationWaitMinMs,
                    simulation.params().destinationWaitMaxMs);
            simulation.log("%s is trying to return from Side %s to Side %s",
                    getName(), targetSide, origin);

            // Return trip: from the other side back to origin.
            currentSide = targetSide;
            targetSide = origin;
            simulation.passTollAndJoinQueue(this, currentSide);
            simulation.boardFerry(this, currentSide);
            waitUntilUnloaded();

            simulation.markCompleted(this);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            simulation.log("%s was interrupted", getName());
        }
    }
}
