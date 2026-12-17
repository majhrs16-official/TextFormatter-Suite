package me.majhrs16.suite.performance.regression;

public enum PerformanceMetric {
    P99_LATENCY("latencia p99"),
    THROUGHPUT("throughput"),
    HEAP_USED("heap");

    private final String label;

    PerformanceMetric(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
