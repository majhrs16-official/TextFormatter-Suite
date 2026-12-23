# Auditoría agéntica de consolidación — TextFormatter Suite

> **Tipo:** agéntica (`@consolidar`), reemplaza por completo al informe anterior. No sustituye
> AUD-1/AUD-2 manuales.
> **Fecha:** 2026-12-22 · **Commit:** `f1a94999` · **Base:** pre-release 1.0
> **Alcance:** 47 módulos Gradle de `settings.gradle` + editor web; contratos ADR-039 a ADR-047.
> **Gate:** `./gradlew build checkArchitecture checkLocks --no-daemon` → **BUILD SUCCESSFUL**
> (401 tareas, ~42 s).
> **Tests:** 2.374 ejecutados, 0 fallos, 0 errores, 10 omitidos (45 módulos con XML).
> **Arquitectura:** 40 módulos neutrales/adaptadores escaneados sin violaciones.
> **Locks:** 48 proyectos con lockfile; 0 sin lockfile.
> **Cobertura:** `jacocoTestReport` con 28 módulos reportados; 19 subproyectos sin reporte.
> **Editor web:** `npm run check` verde: formato + lint (0 errores, 38 warnings), 11 suites
> unitarias (901 aserciones) y 10 scripts de integración, 0 fallos.

## 1. Resumen ejecutivo

La base ejecutable está sana en lo verificado: gate completo verde, 2.374 tests Java sin fallos,
arquitectura neutral respetada, lockfiles completos, taxonomía y contratos estructurales aplicados
(ADR-039 a ADR-047) y editor web con unidad e integración dentro de `check`.

No se detectó deuda P0 ni P1 de código en los candidatos revisados de `C0.6`. Los defectos
corregidos y cubiertos con regresión son: preflight del buffer de resultados `HOST`, atomicidad de
decisión de ruta + escrituras de propiedad, invalidación de unidad ante segunda decisión/mutación,
validación exacta de canal en `permissionCheck` y fallo cerrado de sesión Wasm tras invalidación.
Los antiguos huecos estructurales C-01 a C-06 del informe de `d84b4244` están cerrados en código y
tests enfocados; el detalle de su verificación queda en §3.

**Veredicto:** el código auditado no bloquea por P0/P1; `C0` sigue abierto por decisiones,
evidencia y revisión humana, no por defectos confirmados en lo inspeccionado. No está listo para
producción ni escala: el E2E real en Spigot/Paper/Fabric/Velocity permanece diferido a `E2E.1`
después de `1.0.0` y AUD-1/AUD-2 siguen pendientes. Toda combinación no probada es **desconocida**.

## 2. Evidencia ejecutada

| Comprobación | Resultado | Evidencia |
|---|---|---|
| Gate Gradle completo | Verde, 401 tareas (~42 s) | `./gradlew build checkArchitecture checkLocks --no-daemon` |
| Tests Java | 2.374 / 0 fallos / 0 errores / 10 omitidos | XML de 45 módulos en `src/**/build/test-results/test/` |
| `checkArchitecture` | 40 módulos escaneados, sin violaciones | ejecución posterior: `BUILD SUCCESSFUL` en 15 s |
| `checkLocks` | 48 proyectos con lockfile, 0 sin lockfile | ejecución posterior: `BUILD SUCCESSFUL` en 15 s |
| Cobertura JaCoCo | 28 reportes; 19 subproyectos sin reporte | `src/**/build/reports/jacoco/test/jacocoTestReport.xml` |
| Editor web | Formato/lint/unidad/integración verdes; 0 fallos | `cd src/tools/web-editor && npm run check` |
| `git diff --check` | Limpio antes de este reemplazo documental | ejecución local |

**No comprobado aquí:** E2E real en Spigot/Paper/Fabric/Velocity; soak/performance nocturno;
revisión humana función por función de AUD-1/AUD-2; penetración, red real ni escala tipo
Hypixel. Todo eso queda **desconocido**, no verde.

## 3. Cierre de hallazgos estructurales anteriores

| ID anterior | Estado actual | Evidencia verificable |
|---|---|---|
| C-01 nombres/taxonomía ADR-043 | Cerrado | `settings.gradle` usa `src/{core,manager,host,sync,packages,harness}` y nombres `host-*`, `sync-*`; commit `d4c2ff31` aplicó `SuiteLogger`, `SyncConnector` e `iflow-wasm` sin alias. |
| C-02 bootstrap/seed ADR-042 | Cerrado en código | `32ae7261`; host con bootstrap mínimo, seed `manager-spi`/`manager-core`/`manager-apt`, prioridad instalado > seed, fallo explícito y `RESTART_REQUIRED` cubiertos por tests. |
| C-03 storage ADR-044 | Cerrado en código | `9a293ed4` + `842364ad`; `storage-core`/`storage`, codecs YAML/JSON estrictos, backend activo, rechazo de layout mixto y consumidores migrados a `ConfigStorage`. |
| C-04 ingreso sync ADR-045 | Cerrado en código | `3d1e3ec4`; `MessageOrigin`, bus `route -> format -> sync`, exclusión de origen, dedup/ACK por origen/mundo, NACK explícito y `SyncConnector`. |
| C-05 Velocity ADR-039 | Cerrado en código y tests; E2E pendiente | `a0bf53f9` a `acc85b15`; retiro del sink viejo, codec sin pérdida, `sync-velocity-core` (frame/HMAC/replay/dedup/ledger), `host-velocity`, proxy y cliente con tests de motores y transporte fake. |
| C-06 VM/biOS/XIP ADR-040/041/047 | Cerrado en código | `041529f1` + `c55ea6fd`; bloques VM aislados y `FLOWROM` v4 con ROM `0x0000_0000–0x00EF_FFFF` y BIOS XIP `0x00F00000–0x00FF_FFFF`, rechazo de v3 y coherencia MMU/TLB. |
| C-07 cobertura | Abierto como deuda P3 | Ver §4: 10 módulos con reporte bajo 70 % y 19 subproyectos sin reporte; no es P0/P1. |
| C-08 E2E real | Diferido a `E2E.1` | Posterior a `1.0.0` según ADR-034; permanece **desconocido**. |
| C-09 AUD-1/AUD-2 | Pendiente humano | No lo ejecuta ni sustituye un agente. |
| C-10 higiene del árbol | Cerrado en el commit auditado | Árbol limpio; cambios de esta pasada solo documentales. |

## 4. Hallazgos vigentes y bloqueos de `C0`

| ID | Severidad | Tipo | Hallazgo verificable | Evidencia |
|---|---|---|---|---|
| C0-01 | Bloqueo de decisión | PL-4 | Límites anti-bomba siguen en baseline provisional (100.000 entradas, 1 GiB total, 256 MiB/archivo, ratio 500:1 sobre 1 MiB) sin corpus real. | `PLAN.md` PL-4; `src/tools/web-editor/tests/unit/zip.test.cjs` |
| C0-02 | Bloqueo de decisión | PL-5 | Sin ADR aceptado: `mirrors.yml`, relay/directo, protocolo incremental, multi-servidor, telemetría, autorización, cifrado, cliente MQTT/WebSocket y límites de operación están abiertos. | `PLAN.md` PL-5 |
| C0-03 | Bloqueo de decisión | PL-6 | Sin ADR: ext4/FAT32 requiere revisión legal, modelo de coherencia de caches, presencia sync por `HOST`, partición persistente y rediseño/compatibilidad del editor de nodos. | `PLAN.md` PL-6 |
| C0-04 | Bloqueo humano | AUD-1/AUD-2 | Revisiones manuales función por función pendientes; esta auditoría agéntica no las sustituye. | `PLAN.md` Revisiones manuales |
| C0-05 | Deuda P3 | Cobertura | Diez módulos con reporte están bajo 70 % de línea: `sync-discord-jda` 10,9 %, `host-fabric` 20,7 %, `sync-fabric` 25,6 %, `host-bukkit` 30,3 %, `coretranslator` 61,0 %, `iflow-firewall` 61,7 %, `messages` 65,0 %, `observability` 65,1 %, `sync-discord` 65,9 %, `transport` 66,8 %. | JaCoCo XML de 28 reportes |
| C0-06 | Deuda P3 | Reporte de cobertura | 19 de 47 subproyectos no generan `jacocoTestReport`; no se puede afirmar su cobertura por línea. | `settings.gradle` frente a 28 reportes XML |
| C0-07 | Deuda P3 | Calidad web | `eslint` pasa con 0 errores pero conserva 38 warnings (`no-unused-vars`, `no-undef` en scripts históricos). | salida de `npm run check` |
| C0-08 | Diferido | E2E | Sin prueba real de plataformas, backend JSON, navegador/servidor ni instalación en producción; todo ello queda posterior a `1.0.0`. | ADR-034; `PLAN.md` E2E.1 |

## 5. Verificación `C0.6` de los arreglos finales

| Área | Comprobación | Tests de regresión |
|---|---|---|
| Buffer de resultados `HOST` | `HostAbi` llama a `DataMemory.verifyWritable(address, length)` antes de escribir; un fallo parcial no deja bytes escritos. | `HostAbiTest.partialResultWriteOnFaultLeavesBufferUntouched` |
| Decisión de ruta atómica | `HostBridge.commitRouteDecision` aplica decisión + escrituras juntas; entrega fallida no aplica escrituras. | `HostAbiTest.failedDeliveryDecisionDoesNotApplyWrites`; `HostAbiTest.FakeBridge` |
| Invalidación de unidad | Segunda mutación de canal o segunda `ROUTE_DECISION` restaura el mensaje original, limpia decisión e invalida la unidad; operaciones posteriores fallan. | `V3HostBridgeTest.appliesChannelMutationAndRejectsSecondChange`, `rejectsSecondDecisionForTheSameUnit`; `WasmPolicyEngineTest.syncInvokeRejectsASecondChannelMutation` |
| Permisos fail-closed | `permissionCheck` exige actor/canal/permiso no vacíos y canal exacto en `ChannelRegistry` antes de consultar `PermissionChecker`. | `V3HostBridgeTest.permissionCheckRequiresAKnownChannel` |
| Sesión Wasm | `PolicySession.syncInvoke` rechaza unidades invalidadas y segunda mutación con `SyncResult.Conflict`; `outcome()` falla explícitamente. | `WasmPolicyEngineTest`; `SyncBridgeParityTest` |
| Documentación de contrato | README de `iflow/32` y `iflow/wasm` reflejan preflight, atomicidad, validación de inbox y fallo cerrado. | revisión documental |

`PUSH`/`POP` con alias de `SP` no se cambiaron: el contrato congelado no define precedencia de
alias y no se inventó comportamiento. Queda como pregunta de contrato si alguna vez se exige.

## 6. Verificación `C0.7` en modo read-only

**Contexto y carga de ADR (C15):** verificado en `AGENTS.md`:

- `philosophy.md` es lectura obligatoria inicial y relectura obligatoria tras compactación.
- `PLAN.md` y `ADR.md` **no se cargan automáticamente**; se consultan cuando la tarea los requiere.
- La frase obligatoria de relectura tras compactación está presente literalmente.
- Las descripciones operativas C1–C19 están sincronizadas y `AUDITORIA.md` no es lectura
  obligatoria.
- `docs/prompts/contexto/proyecto.md` pide consultar `PLAN.md` y el ADR aplicable antes de tocar
  código/documentación; es consulta bajo demanda y no contradice C15.
- No se encontró configuración del repositorio que cargue `ADR.md` automáticamente al compactar.

**Huecos no bloqueantes en `philosophy.md` (solo diagnóstico, sin editar `docs/prompts/`):**

1. **Pragmas/supresiones:** no hay regla explícita sobre supresiones de compilador/lint
   (`@SuppressWarnings`, `eslint-disable`, `NOPMD`, etc.), su justificación o caducidad.
2. **Estilo de desarrollo:** no hay convenciones generales de formato, estructura de tests/nombres
   de test ni estilo de commits dentro de `philosophy.md`; parte vive en `AGENTS.md`, ADR-043 o
   herramientas.
3. **Casos límite transversales:** C5/C13/C17 exigen fallo explícito y consecuencia natural, pero no
   hay pauta general sobre determinismo temporal, concurrencia/propiedad de estado mutable, charset
   o límites numéricos fuera de cada especificación.
4. **Pautas generales de dependencias/licencias:** `checkLocks` y ADR-044/PL-6 exigen control, pero
   `philosophy.md` no formula una regla C explícita de que toda dependencia/licencia nueva requiere
   ADR y lockfile actualizado.

Ninguno de estos huecos bloquea `C0`; cualquier cambio en `docs/prompts/` requiere autorización
explícita. En esta pasada no se modificó ningún archivo bajo `docs/prompts/`.

## 7. Rúbrica de evidencia por dimensión

No se emite un puntaje binario por módulo sin nueva medición de madurez; la rúbrica cuantitativa
de `tools/project-metrics/` no sustituye E2E ni revisión humana. La matriz verificable de esta
pasada es:

| Dimensión | Estado | Evidencia / límite |
|---|---|---|
| Contratos ADR-039 a ADR-047 | Cumple en código y tests enfocados | §3 y §5; sin E2E real |
| Integración y compilación | Cumple | Gate completo verde; 47 módulos + editor |
| Arquitectura neutral | Cumple | 40 módulos escaneados sin violaciones |
| Tests automatizados | Cumple con deuda de cobertura | 2.374 tests, 0 fallos; 10 módulos < 70 % y 19 sin reporte |
| Seguridad | Parcial / **desconocido** en revisión humana | Pruebas automatizadas de contratos; AUD-1/AUD-2 y pentest pendientes |
| Documentación | Cumple con huecos C0.7 identificados | README de módulos y documentación viva; `docs/prompts/` de solo lectura |
| E2E real y escala | **Desconocido** | Diferido a `E2E.1` posterior a `1.0.0`; no declarado probado |

## 8. Orden inmediato

1. Cerrar decisiones PL-5 (`C0.2`) y datos/límites PL-4 (`C0.1`); después decidir PL-6 (`C0.3`).
2. Mantener AUD-1/AUD-2 como revisión humana separada.
3. No iniciar `NF-1`…`NF-8` hasta cerrar `C0`; no declarar E2E ni producción antes de `E2E.1`.
