# Auditoría agéntica de consolidación — TextFormatter Suite

> **Tipo:** agéntica (`@consolidar`), no sustituye AUD-1/AUD-2.
> **Fecha:** 2026-12-19 · **Commit:** `d84b4244` · **Base:** pre-release 1.0
> **Alcance:** 44 módulos Gradle de `settings.gradle` + editor web; contratos ADR-039 a ADR-046.
> **Gate:** `./gradlew build checkArchitecture checkLocks --no-daemon` → **BUILD SUCCESSFUL** (58 s).
> **Tests:** 2.254 ejecutados, 0 fallos, 0 errores, 10 omitidos (44 módulos con XML).
> **Arquitectura:** 37 módulos neutrales/adaptadores escaneados sin violaciones.
> **Locks:** 45 proyectos con lockfile; 0 sin lockfile.
> **Cobertura:** `jacocoTestReport` ejecutado; 29 módulos con reporte, 15 sin reporte.
> **Editor web:** `npm run check` verde: formato + lint + 561 aserciones unitarias + 120 de
> integración (681 en total), 0 fallos.

## 1. Resumen ejecutivo

La base ejecutable está sana en lo verificado: gate verde, 2.254 tests java sin fallos, arquitectura
neutral respetada, lockfiles completos y editor web con integración dentro de `check`. No se detectó
P0 en la evidencia ejecutada. Los antiguos TF-001 a TF-012 no se reabren por esta pasada salvo lo
que contradiga los ADR nuevos; la deuda principal ya no es un fallo puntual, sino la brecha entre
los contratos aceptados el 2026-12-19 (ADR-040 a ADR-046) y el código vigente.

**Veredicto:** **0/44 módulos consolidados** para el contrato nuevo; la rúbrica global es
**69/100** con varios `desconocido` de seguridad/E2E. No está listo para producción ni escala:
E2E real sigue diferido a E2E.1 (ADR-034) y la reconversión estructural está pendiente.

## 2. Evidencia ejecutada

| Comprobación | Resultado | Evidencia |
|---|---|---|
| Gate Gradle | Verde, 58 s | `/tmp/opencode/gate-consolidar.log`; `BUILD SUCCESSFUL` |
| Tests Java | 2.254 / 0 fallos / 0 errores / 10 omitidos | XML en `src/*/build/test-results/test/` |
| `checkArchitecture` | 37 módulos escaneados, sin violaciones | log del gate |
| `checkLocks` | 45 proyectos con lockfile, 0 sin lockfile | log del gate |
| Cobertura JaCoCo | 29 reportes; 15 módulos sin reporte | `src/*/build/reports/jacoco/test/jacocoTestReport.xml` |
| Editor web | 681 aserciones verdes; formato/lint verdes | `src/web-editor`, `npm run check` |
| `git diff --check` | Limpio | ejecución local |

**No comprobado aquí:** E2E real en Spigot/Paper/Fabric/Velocity; soak/performance nocturno;
revisión línea a línea de seguridad; AUD-1/AUD-2 humanas; comportamiento bajo red real. Todo eso
queda `desconocido`, no verde.

## 3. Hallazgos

| ID | Severidad | Tipo | Hallazgo verificable | Evidencia |
|---|---|---|---|---|
| C-01 | P1 | Deuda estructural | Nombres y taxonomía ADR-043 sin aplicar: siguen los 44 módulos con rutas planas antiguas (`src/sync-velocity`, `src/spigot-host`, `src/fabric-host`), no `src/{core,manager,host,sync,packages,tools,harness}`. | `settings.gradle:16-57`; `build.gradle:131,151-152,183` |
| C-02 | P1 | Empaquetado/actualización | No está implementado ni verificado el contrato ADR-042 de seed embebido manager/apt/dpkg con prioridad instalado > seed, actualización normal y host adapter con `RESTART_REQUIRED`. El shadow JAR actual incluye manager/apt y excluye features, pero no demuestra el protocolo de seed. | `src/spigot-host/build.gradle:69-114`; `jar tf` del JAR 1.0.0 contiene `me/.../manager/` |
| C-03 | P1 | Configuración/persistencia | No existen módulos `storage-core` ni `storage` (ADR-044); no hay backend JSON ni selección explícita de backend. Sigue el modelo YAML actual. | `settings.gradle`; `src/suite-runtime/.../SuiteRuntime.rebuildPipeline` carga config YAML |
| C-04 | P1 | Contrato sync | ADR-045 sin implementar: no existe `MessageOrigin`; el dedup global de `DefaultSyncBus` usa solo `message.id` (ventana 60 s) y puede suprimir mundos distintos; `deliverTo` con lista vacía devuelve lista vacía; el inbound se reenvía sin origen normalizado. | `src/core-api/.../spi/SyncBus.java:31,218`; `SyncListener.java:13`; `DefaultSyncBus.java:92-93,238-265,653-662,1401-1409` |
| C-05 | P1 | Contrato Velocity/codec | ADR-039/ADR-043 sin implementar: siguen `VelocitySink`, `VelocityConfig`, `VelocityPlugin`, `dynamicDiscovery=true`, `* -> chat.hub`; `velocity.md` ya exige `host-velocity` y roles nuevos. `MessageCodec` sigue perdiendo `Formats.formats()`, formatos de tooltip, `Actor.language()` y el canal de `Direction.SPECIFIC` (reconstruye `Direction.specific(Channel.CHAT, ...)`). | `src/sync-velocity-core/.../VelocityConfig.java:20,35`; `VelocitySink.java:345`; `src/transport/.../MessageCodec.java:91-113,193,225-268` |
| C-06 | P1 | VM/BIOS/XIP | ADR-040/041 sin implementar: no hay organización formal por bloques hardware ni BIOS separado de ROM/XIP; el código actual mantiene packages por línea (`iflow-16`, `iflow-32`) y el layout ROM vigente. | `src/iflow-16/src/main/java/.../iflow/vm`; `src/iflow-32/src/main/java/.../iflow/vm`; ADR-040/041 |
| C-07 | P2 | Cobertura | 13 módulos con reporte JaCoCo están por debajo del 70 % de línea: `sync-discord-jda` 10,9 %, `sync-fabric` 12,0 %, `fabric-host` 20,7 %, `spigot-host` 30,3 %, `transport` 38,8 %, `sync-velocity` 42,3 %, `coretranslator` 61,0 %, `iflow-firewall` 61,7 %, `messages` 65,0 %, `observability` 65,7 %, `sync-velocity-core` 66,7 %, `sync-discord` 67,5 %, `sync-websocket` 69,4 %. Otros 15 módulos no tienen reporte JaCoCo (sin plugin o sin `jacocoTestReport`). | reportes XML; salida `jacocoTestReport` |
| C-08 | P2 | E2E | Sin E2E real en Spigot/Paper, Fabric ni Velocity; solo smoke/compilación y tests de paquete. `E2E.1` permanece bloqueado por release `1.0.0`. | `PLAN.md` E2E.1/TF-012; ADR-034 |
| C-09 | P2 | Revisión humana | AUD-1/AUD-2 siguen pendientes; esta auditoría agéntica no revisa línea a línea contratos de seguridad y no puede declarar cerrados esos ciclos. | `PLAN.md` AUD-1/AUD-2 |
| C-10 | P3 | Higiene del árbol | `docs/prompts/especificaciones/new-features.md` está sin seguimiento en Git; no forma parte del commit auditado y no debe mezclarse en el próximo cambio. | `git status --short` |

## 4. Rúbrica por módulo

12 comprobaciones binarias por módulo (contrato, integración, arquitectura, tests, seguridad y
documentación). `C` cumple, `I` incumple, `D` desconocido; puntaje = `C / 12 * 100`. Un `D` no
suma y no se convierte en verde por compilar. La ponderación global por dimensión es 25% contrato,
20% integración, 15% arquitectura, 20% tests, 10% seguridad y 10% documentación: **69/100**.

| Módulo | C | I | D | Puntaje | Deuda principal |
|---|---:|---:|---:|---:|---|
| core-api | 7 | 2 | 3 | 58,3 | Sin `MessageOrigin`, storage; sin reporte |
| core-render | 7 | 2 | 3 | 58,3 | 3 tests; sin reporte |
| kernel | 9 | 1 | 2 | 75,0 | Seguridad/E2E desconocidos |
| suite-runtime | 7 | 2 | 3 | 58,3 | Sin storage/bootstrap; sin reporte |
| logger | 9 | 1 | 2 | 75,0 | Seguridad/E2E desconocidos |
| iflow | 9 | 1 | 2 | 75,0 | Seguridad/E2E desconocidos |
| iflow-16 | 8 | 1 | 3 | 66,7 | ADR-040/041 pendientes; E2E |
| iflow-32 | 8 | 1 | 3 | 66,7 | ADR-040/041 pendientes; E2E |
| iflow-wasm | 8 | 1 | 3 | 66,7 | Sin reporte; E2E |
| iflow-firewall | 7 | 2 | 3 | 58,3 | Cobertura 61,7%; legacy SpEL |
| host | 8 | 1 | 3 | 66,7 | Config/storage pendientes; cobertura 88,3% |
| textformatter | 9 | 1 | 2 | 75,0 | Seguridad/E2E desconocidos |
| chattranslator | 8 | 1 | 3 | 66,7 | Sin reporte; dependencia de backends |
| coretranslator | 7 | 2 | 3 | 58,3 | Cobertura 61,0%; legacy Bukkit/PAPI |
| gtranslate | 8 | 1 | 3 | 66,7 | Sin reporte; scraping frágil |
| ltranslate | 8 | 1 | 3 | 66,7 | Sin reporte; E2E |
| sync-http | 8 | 1 | 3 | 66,7 | ADR-045 pendiente |
| sync-socket | 8 | 1 | 3 | 66,7 | ADR-045 pendiente |
| sync-discord | 7 | 2 | 3 | 58,3 | Cobertura 67,5%; ADR-045 pendiente |
| sync-discord-jdk | 8 | 1 | 3 | 66,7 | ADR-045 pendiente |
| sync-discord-jda | 6 | 3 | 3 | 50,0 | Cobertura 10,9%; ADR-045 pendiente |
| sync-telegram | 8 | 1 | 3 | 66,7 | ADR-045 pendiente |
| sync-websocket | 7 | 2 | 3 | 58,3 | Cobertura 69,4%; ADR-045 pendiente |
| sync-velocity-core | 6 | 3 | 3 | 50,0 | Contrato viejo, `dynamicDiscovery`; cobertura 66,7% |
| sync-velocity | 5 | 4 | 3 | 41,7 | Plugin viejo; cobertura 42,3%; ADR-039 |
| sync-bus | 7 | 2 | 3 | 58,3 | Dedup global por `message.id`; ADR-045 |
| sync-common | 8 | 1 | 3 | 66,7 | ADR-045 pendiente |
| sync-bukkit | 8 | 1 | 3 | 66,7 | ADR-043/045 pendientes |
| sync-fabric | 6 | 3 | 3 | 50,0 | Cobertura 12,0%; ADR-043/045 pendientes |
| observability | 7 | 2 | 3 | 58,3 | Cobertura 65,7%; E2E |
| extension-api | 8 | 1 | 3 | 66,7 | Sin reporte; integración E2E |
| example-extension | 8 | 1 | 3 | 66,7 | 3 tests; sin reporte |
| manager-spi | 7 | 2 | 3 | 58,3 | ADR-042 pendiente; sin reporte |
| manager-core | 7 | 2 | 3 | 58,3 | ADR-042 pendiente; sin reporte |
| manager-apt | 7 | 2 | 3 | 58,3 | ADR-042 pendiente; sin reporte |
| presets | 8 | 1 | 3 | 66,7 | Sin reporte; E2E |
| inworld | 9 | 1 | 2 | 75,0 | E2E real desconocido |
| spigot-host | 6 | 3 | 3 | 50,0 | Cobertura 30,3%; nombre/taxonomía viejos |
| fabric-host | 6 | 3 | 3 | 50,0 | Cobertura 20,7%; nombre/taxonomía viejos |
| transport | 7 | 2 | 3 | 58,3 | Cobertura 38,8%; codec lossy |
| messages | 7 | 2 | 3 | 58,3 | Cobertura 65,0%; 8 tests |
| loadtest | 8 | 1 | 3 | 66,7 | Sin reporte; benchmark no reejecutado |
| tester | 9 | 1 | 2 | 75,0 | E2E real desconocido |
| performance | 8 | 1 | 3 | 66,7 | Sin reporte; gate nocturno no reejecutado |

**Editor web:** formato, lint, 681 aserciones verdes; sin E2E real de navegador/servidor y sin
prueba de instalación en producción. No se incluye en los 44 módulos Gradle.

## 5. Orden de consolidación propuesto

1. **CON-1 (cerrado con este informe):** auditoría base y priorización; no modifica código.
2. **EST-1:** aplicar ADR-043 (nombres y taxonomía) como cambio mecánico aislado; después ADR-042
   (bootstrap/seed/actualización del host) con tests de prioridad instalado > seed y `RESTART_REQUIRED`.
3. **STG-1:** introducir `storage-core` y `storage` con YAML/JSON, fuente única y rechazo explícito
   de formatos no representables (ADR-044).
4. **SYN-1:** generalizar `MessageOrigin`, exclusión de origen, entrega local, dedup/ACK y
   `Ordering.NONE`; base para completar Velocity ADR-039.
5. **VM-1:** separar bloques hardware de iFlow y capa suite con tests por bloque (ADR-040).
6. **VM-2:** BIOS/ROM/XIP bajo ADR-041 antes de tocar formatos vigentes.
7. **Velocity:** implementar fases de `velocity.md` sobre las bases anteriores; después recién
   abrir features futuras.

## 6. Bloqueos y límites del veredicto

- E2E real solo después de `1.0.0` (E2E.1); cualquier plataforma no probada es **desconocida**.
- La rúbrica mide evidencia recolectada en este commit, no rendimiento, escala ni estabilidad bajo
  carga real.
- Seguridad: no se hizo auditoría de penetración ni revisión humana función por función; AUD-1/AUD-2
  siguen pendientes.
- `docs/prompts/especificaciones/new-features.md` sin seguimiento queda fuera del alcance hasta que
  se decida su destino.
