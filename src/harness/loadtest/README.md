# loadtest — Load Testing Utilities

> **Purpose**: Provides utilities for load testing the TextFormatter Suite pipeline.

---

## 1. Responsibilities

- **Load generation** — simulates high-volume message throughput
- **Performance measurement** — latency, throughput, error rates
- **Stress testing** — identifies bottlenecks under load
- **Performance regression gate** — soak p99/throughput/heap y alerta si supera el 10 %
- **JMH benchmarks** — `MessageProcessingBenchmark` sobre pipeline, escape, routing y rate limit

---

## 2. Non-Responsibilities

- **No production code** — testing only
- **No platform-specific code** — pure Java

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `performance` | Harness | `PerformanceProbe`, gate y baseline store del soak |
| JMH `1.37` | Harness | Generación y ejecución de benchmarks |
| `host`, `textformatter`, `iflow` | Harness | Fixture real del pipeline en `HostFixture` |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `host-fabric` | Load testing integration |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `HostFixture` | Monta el pipeline real con configuración temporal |
| `MessageProcessingBenchmark` | Benchmarks JMH del pipeline y sus etapas |
| `PerformanceGateMain` | Soak repetible y comparación contra baseline con alerta >10 % |

### Performance gate

```sh
./gradlew :src:loadtest:performanceGate --no-daemon
./gradlew :src:loadtest:performanceGate -PsoakUpdateBaseline=true --no-daemon
./gradlew :src:loadtest:jmh --no-daemon
```

`performanceGate` mide p99, throughput y heap retenido con la mediana de varias rondas y los
compara con `src/harness/loadtest/config/performance-baseline.properties`. Imprime `ALERTA` y falla si una
métrica regresa más del 10 % (`-PperformanceMaxRegression=0.10`). Ajustables:
`-PsoakIterations=2000`, `-PsoakRounds=5`, `-PsoakWarmup=500`,
`-PperformanceBaseline=<ruta>`. El baseline se actualiza solo de forma explícita con
`-PsoakUpdateBaseline=true`.

En `MessageProcessingBenchmark`, `dispatcherSingleRecipient` usa un destinatario explícito y
`dispatcherMultipleRecipients` resuelve 50 actores reales vía `Direction.all()`;
`dispatcherMultipleRecipientsParallel` repite el mismo despacho con `iflow.engine.parallel=true`
para comparar el valor por defecto secuencial con el fan-out opcional.

---

## 6. Exploration Path

```
1. src/main/java/.../loadtest/HostFixture.java
2. src/main/java/.../loadtest/benchmark/MessageProcessingBenchmark.java
3. src/main/java/.../loadtest/performance/PerformanceGateMain.java
4. config/performance-baseline.properties
```

---

## 7. Related Modules

- [performance](../performance/README.md) — Perfilado, medidor y gate de regresión durante load tests
- [observability](../../packages/observability/README.md) — Metrics during load tests
- [host-fabric](../../host/fabric/README.md) — Consumer