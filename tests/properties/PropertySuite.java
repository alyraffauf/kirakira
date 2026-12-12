package town.aly.luma;

import java.util.LinkedHashMap;
import java.util.Map;

public final class PropertySuite {
    private interface Suite {
        void run(long seed, int cases) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        long seed = Long.parseLong(System.getenv("SEED"));
        int cases = Integer.parseInt(System.getenv("CASES"));
        if (cases < 1) throw new IllegalArgumentException("CASES must be positive");
        String selected = System.getenv("SUITE");
        Map<String, Suite> suites = new LinkedHashMap<>();
        suites.put("shelf", ShelfProperties::run);
        suites.put("input", InputProperties::run);
        suites.put("navigation", NavigationProperties::run);
        suites.put("collections", CollectionProperties::run);
        suites.put("hash", HashProperties::run);
        suites.put("art", ArtProperties::run);
        suites.put("scan", (s, n) -> ScanProperties.run());
        if (!selected.equals("all") && !suites.containsKey(selected))
            throw new IllegalArgumentException("Choose a suite from " + suites.keySet());
        for (var entry : suites.entrySet()) {
            if (!selected.equals("all") && !selected.equals(entry.getKey())) continue;
            System.out.printf(
                    "SEED=%d CASES=%d ./test.sh --properties %s%n", seed, cases, entry.getKey());
            entry.getValue().run(seed, cases);
        }
        System.out.println("Property checks passed");
    }
}
