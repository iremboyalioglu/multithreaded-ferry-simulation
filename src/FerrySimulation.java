import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class FerrySimulation {
    public static void main(String[] args) throws InterruptedException {
        Simulation.Params params = new Simulation.Params();

        int carCount = 12;
        int minibusCount = 10;
        int truckCount = 8;
        int totalVehicles = carCount + minibusCount + truckCount;

        Side ferryStart = randomSide();
        Simulation simulation = new Simulation(params, ferryStart, totalVehicles);
        simulation.stats().start();
        simulation.log("Simulation started. Ferry initial side = %s", simulation.initialFerrySide());

        List<Vehicle> vehicles = new ArrayList<>();
        for (int i = 1; i <= carCount; i++) {
            vehicles.add(new Vehicle(simulation, Vehicle.Kind.CAR, i, randomSide()));
        }
        for (int i = 1; i <= minibusCount; i++) {
            vehicles.add(new Vehicle(simulation, Vehicle.Kind.MINIBUS, i, randomSide()));
        }
        for (int i = 1; i <= truckCount; i++) {
            vehicles.add(new Vehicle(simulation, Vehicle.Kind.TRUCK, i, randomSide()));
        }

        Collections.shuffle(vehicles);
        for (Vehicle vehicle : vehicles) {
            simulation.log("%s created (origin = %s, units = %d)",
                    vehicle.getName(), vehicle.origin(), vehicle.units());
        }

        Ferry ferry = new Ferry(simulation);
        ferry.start();

        for (Vehicle vehicle : vehicles) {
            vehicle.start();
        }

        for (Vehicle vehicle : vehicles) {
            vehicle.join();
        }
        ferry.join();

        simulation.stats().end();
        printStatistics(simulation, params, totalVehicles);
    }

    private static Side randomSide() {
        return ThreadLocalRandom.current().nextBoolean() ? Side.A : Side.B;
    }

    private static void printStatistics(Simulation simulation,
                                        Simulation.Params params,
                                        int totalVehicles) {
        Simulation.Snapshot snapshot = simulation.stats().snapshot();
        double totalSeconds = (snapshot.endNs() - snapshot.startNs()) / 1_000_000_000.0;
        double avgWaitPerVehicle = totalVehicles == 0
                ? 0.0
                : snapshot.totalWaitingMs() / (double) totalVehicles;
        double avgWaitPerBoarding = snapshot.waitingSamples() == 0
                ? 0.0
                : snapshot.totalWaitingMs() / (double) snapshot.waitingSamples();
        double utilization = snapshot.trips() == 0
                ? 0.0
                : snapshot.transportedUnits() / (double) (snapshot.trips() * params.ferryCapacity);

        System.out.println();
        System.out.println("===== STATISTICS =====");
        System.out.printf("Total simulation time: %.3f seconds%n", totalSeconds);
        System.out.printf("Vehicles completed: %d/%d%n", snapshot.completedVehicles(), totalVehicles);
        System.out.printf("Average waiting time per vehicle: %.2f ms%n", avgWaitPerVehicle);
        System.out.printf("Average waiting time per boarding: %.2f ms%n", avgWaitPerBoarding);
        System.out.printf("Maximum waiting time: %d ms%n", snapshot.maxWaitingMs());
        System.out.printf("Number of ferry trips: %d%n", snapshot.trips());
        System.out.printf("Ferry utilization ratio: %.3f%n", utilization);
        System.out.println("======================");
    }
}
