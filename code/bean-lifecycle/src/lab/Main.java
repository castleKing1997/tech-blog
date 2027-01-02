package lab;

/** Runs every lab in one JVM, so the whole log comes from a single run. */
public class Main {

    public static void main(String[] args) {
        // Spring logs through JUL by default; drop the handlers so the console keeps only this run's lines.
        java.util.logging.LogManager.getLogManager().reset();
        Lab.env();
        step("Lab1Order", new Runnable() {
            public void run() {
                Lab1Order.run();
            }
        });
        step("Lab1Scale", new Runnable() {
            public void run() {
                Lab1Scale.run();
            }
        });
        step("Lab3Cycle", new Runnable() {
            public void run() {
                Lab3Cycle.run();
            }
        });
        step("Lab2Self", new Runnable() {
            public void run() {
                Lab2Self.run();
            }
        });
        step("Lab4TwoIdentities", new Runnable() {
            public void run() {
                Lab4TwoIdentities.run();
            }
        });
        step("Lab5Destroy", new Runnable() {
            public void run() {
                Lab5Destroy.run();
            }
        });
        Lab.out("END", "all labs finished");
    }

    private static void step(String name, Runnable body) {
        System.out.println();
        Lab.out("RUN", "=== " + name + " ===");
        try {
            body.run();
        } catch (Throwable t) {
            Lab.out("FAIL", name + " -> " + t.getClass().getName() + " | " + t.getMessage());
        }
    }
}
