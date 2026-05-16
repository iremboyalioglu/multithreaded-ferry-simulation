import java.util.concurrent.ThreadLocalRandom;

public final class Ferry extends Thread {
    private final Simulation simulation;

    public Ferry(Simulation simulation) {
        super("Ferry");
        this.simulation = simulation;
    }

    private void randomSleep(int minMs, int maxMs) throws InterruptedException {
        int time = ThreadLocalRandom.current().nextInt(minMs, maxMs + 1);
        Thread.sleep(time);
    }

    @Override
    public void run() {
        try {
            while (true) {
                Simulation.DeparturePlan plan = simulation.waitForDeparturePlan();
                if (plan == null) {
                    simulation.log("Ferry thread finished");
                    return;
                }

                simulation.depart(plan);
                randomSleep(simulation.params().travelMinMs, simulation.params().travelMaxMs);
                simulation.arriveAndUnload(plan);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            simulation.log("Ferry was interrupted");
        }
    }
}
