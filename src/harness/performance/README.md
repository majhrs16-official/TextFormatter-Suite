# performance — Profiling & Optimization

> **Purpose**: Provides performance profiling, hotspot detection, optimization utilities and regression gating.

---

## 1. Responsibilities

- **Hotspot detection** — `HotspotDetector` identifies performance bottlenecks
- **Profiling** — `PerformanceProfiler` collects method-level timing
- **Cache optimization** — `CacheOptimizer` tunes cache sizes
- **Memory optimization** — `MemoryOptimizer` analyzes heap usage
- **Regression gate** — `PerformanceProbe` + `PerformanceRegressionGate` miden p99/throughput/heap y alertan regresiones >10 %
- **JMH benchmarks** — `PerformanceComponentsBenchmark` mide cache, object pool y profiler

---

## 2. Non-Responsibilities

- **No metrics export** — `observability` handles Prometheus metrics
- **No platform-specific code** — pure Java

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `Module` SPI |
| JMH `1.37` | Harness | Benchmarks `PerformanceComponentsBenchmark` |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `host-bukkit` | Performance monitoring |
| `host-fabric` | Performance monitoring |
| `loadtest` | Soak y gate de regresión del pipeline |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `HotspotDetector` | Detects CPU/memory hotspots via sampling |
| `PerformanceProfiler` | Method-level profiling (async) |
| `CacheOptimizer` | Recommends cache size adjustments |
| `MemoryOptimizer` | Analyzes heap, suggests GC tuning |
| `PerformanceProbe` | Mide p99, throughput y heap con mediana de rondas |
| `PerformanceRegressionGate` | Compara snapshots y reporta regresiones sobre el umbral |
| `PerformanceBaselineStore` | Lee/escribe baseline `version=1.0` con fallo explícito |
| `PerformanceComponentsBenchmark` | JMH de `CacheOptimizer`, `MemoryOptimizer` y `PerformanceProfiler` |

---

## 6. Data Flow

```text
PerformanceProfiler.start() → async sampling
         ↓
HotspotDetector.analyze() → hotspot report
         ↓
CacheOptimizer/MemoryOptimizer → recommendations
         ↓
PerformanceProbe → PerformanceRegressionGate → ALERTA / OK
         ↓
Observability exports metrics
```

---

## 7. Entry Points

| Entry Point | Location | Called By |
|-------------|----------|-----------|
| Module (if any) | — | `ModuleLoader` (legacy descriptor); no runtime activator |
| `:src:performance:jmh` | Gradle JavaExec | Benchmarks JMH |
| `performanceGate` | `:src:loadtest` | Soak contra baseline |

---

## 8. Exploration Path

```
1. HotspotDetector.java                  → Hotspot detection
2. PerformanceProfiler.java              → Profiling
3. CacheOptimizer.java                   → Cache tuning
4. MemoryOptimizer.java                  → Memory analysis
5. regression/PerformanceRegressionGate.java → Umbrales p99/throughput/heap
6. benchmark/PerformanceComponentsBenchmark.java → JMH
```

---

## 9. Related Modules

- [core-api](../../core/api/README.md) — Module SPI
- [observability](../../packages/observability/README.md) — Metrics export
- [host](../../core/pipeline/README.md) — Integration
- [loadtest](../loadtest/README.md) — Soak y gate del pipeline
- [kernel](../../core/kernel/README.md) — Loads module