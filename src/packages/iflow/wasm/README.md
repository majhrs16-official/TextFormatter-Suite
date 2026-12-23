# iflow-wasm — motor de políticas WebAssembly (Chicory)

Módulo de la línea **`iflow-wasm`**: políticas compiladas a WebAssembly (`.wasm`) y ejecutadas en la
JVM con **Chicory**. Es una línea paralela e independiente de **`iflow-16`** (VM legacy de 16 bits)
y **`iflow-32`** (VM de 32 bits); no hereda el ISA `.flow`, el ABI `HOST` ni el modelo BIOS/kernel.

## Estado

**W1, W2 y W3 cerrados en su alcance de motor.** `WasmContract.policyV3()` declara el módulo de
imports `iflow`, sus firmas y el export `decide`; `WasmModuleLoader` valida nombres, firmas,
memoria, `start` y tamaño, y permite instanciar con `ImportValues`. El `TlvCodec` compartido de
`core-api` implementa los buffers; `PolicySession` mantiene el journal read-your-writes y la
decisión única; `PolicyHost` enlaza las host functions `iflow.*`; `WasmPolicyEngine` evalúa un
`.wasm` y devuelve un `PolicyOutcome`. `WasmPolicyRouter` conecta ese resultado con `Router`, exige
SHA-256 del artefacto y recarga automáticamente al cambiar el archivo. La matriz ejecutable de
paridad v3 (W3.5) está cubierta por `IflowEngineParityTest` y `SyncBridgeParityTest`.

| Pieza | Estado |
|---|---|
| Módulo Gradle `:src:iflow-wasm` | ✅ creado |
| Dependencia `com.dylibso.chicory:runtime:1.4.0` | ✅ declarada |
| `WasmModuleLoader` (parsear / validar / instanciar / invocar) | ✅ W2 |
| `WasmContract` + `ValidationResult` | ✅ W2; firmas de imports/exports en W1 |
| `PolicyAbiV3` (nombres, firmas, estados, acciones, propiedades) | ✅ W1 |
| `TlvCodec` (UTF-8 estricto, nulo vs vacío; compartido en `core-api`) | ✅ W1 |
| Host functions `iflow.*` sobre `PolicySession` | ✅ W2 |
| Puente `sync_surface`/`sync_invoke` (docs/prompts/diseno/pipeline-sync-v1.md §16.7) | ✅ 2026-11-13 |
| `WasmPolicyEngine` (evaluación aislada) | ✅ W2 |
| `WasmPolicyRouter` conectado a `Router` | ✅ W3 |
| SHA-256 obligatorio del `.wasm` y hot-reload automático | ✅ W3 |
| Backend `iflow-wasm` para el hub `iflow` | ✅ W3 |
| Matriz de paridad `.flow` v3 vs `.wasm` | ✅ W3.5 (`IflowEngineParityTest`, `SyncBridgeParityTest`) |

## Estructura

```text
src/packages/iflow/wasm/
├── build.gradle
├── README.md
└── src/
    ├── main/java/me/majhrs16/suite/iflow/wasm/
    │   ├── WasmModuleLoader.java
    │   ├── WasmContract.java
    │   ├── ValidationResult.java
    │   ├── PolicyAbiV3.java
    │   ├── PolicyRequest.java
    │   ├── PolicySession.java
    │   ├── PolicyHost.java
    │   ├── PolicyAction.java
    │   ├── PolicyOutcome.java
    │   ├── PolicyException.java
    │   ├── WasmPolicyEngine.java
    │   ├── WasmPolicyRouter.java
    │   ├── IflowWasmActivator.java
    │   └── IflowWasmModule.java
    └── test/java/me/majhrs16/suite/iflow/wasm/
        ├── WasmModuleLoaderTest.java
        ├── WasmTestModule.java
        ├── PolicySessionTest.java
        ├── WasmPolicyEngineTest.java
        ├── SyncBridgeParityTest.java
        ├── WasmPolicyRouterTest.java
        └── IflowWasmActivatorTest.java
```

## Contrato v3 (`WasmContract.policyV3()`)

El contrato se define en `PolicyAbiV3` y se aplica con `WasmContract.policyV3()`. El guest importa
el módulo `iflow`; puede usar un subconjunto de imports, pero cada import usado debe coincidir
exactamente en nombre y firma.

### Export obligatorio

| Export | Firma | Significado |
|---|---|---|
| `decide` | `() -> i32` | Ejecuta la política una vez por mensaje. `0` = OK; otro valor = error de política. |

La decisión de routing **no** se toma por el valor de retorno: se registra llamando a
`iflow.decision(...)`. Esto permite distinguir “la política no decidió” de “la política falló” y
evita que un `decide` vacío entregue por defecto.

### Imports del host

Todas las firmas usan `i32` salvo `now_nanos`, que devuelve `i64`.

| Import | Firma | Uso |
|---|---|---|
| `read_property` | `(scope, property, outPtr, outCap) -> status` | Lee una propiedad y escribe un valor TLV en memoria del guest. |
| `write_property` | `(scope, property, inPtr, inLen) -> status` | Aplica una propiedad editable desde un valor TLV. |
| `transform_apply` | `(kind, inPtr, inLen, outPtr, outCap) -> status` | Resuelve placeholders o detecta idioma; devuelve TLV string. |
| `permission_check` | `(actorPtr, actorLen, nodePtr, nodeLen) -> i32` | `1` si el actor tiene el permiso; `0` si no. |
| `channel_policy` | `(namePtr, nameLen, kind, outPtr, outCap) -> status` | Lee política de envío/recepción/rate de un canal. |
| `decision` | `(action, targetPtr, targetLen, reasonPtr, reasonLen) -> status` | Registra la decisión única de la ejecución. |
| `now_nanos` | `() -> i64` | Reloj monótono para políticas temporales. |
| `log` | `(level, msgPtr, msgLen) -> status` | Auditoría acotada; no entrega ni modifica el mensaje. |
| `sync_surface` | `(inPtr, inLen, outPtr, outCap) -> status` | Publica las superficies de acciones del bus; petición TLV string (backend, vacío = todos), respuesta TLV list. |
| `sync_invoke` | `(inPtr, inLen, outPtr, outCap) -> status` | Invoca una acción publicada; petición TLV map `backend`/`action`/`args`, respuesta TLV map con `status` y `result` o `reason`. |

### Estados

| Código | Nombre | Significado |
|---|---|---|
| `0` | `OK` | Operación completada. |
| `1` | `NOT_FOUND` | Propiedad/canal/valor inexistente. |
| `2` | `BUFFER_TOO_SMALL` | El buffer de salida no cabe; si hay espacio para 4 bytes, se escribe la longitud requerida en little-endian. |
| `3` | `INVALID_ARGUMENT` | Scope, propiedad, tipo TLV o UTF-8 inválido. |
| `4` | `DENIED` | Propiedad de solo lectura o permiso insuficiente. |
| `5` | `CONFLICT` | Segunda llamada a `decision` en la misma ejecución, o segunda mutación de canal en la misma unidad. |
| `6` | `HOST_FAILURE` | Error interno del host; el mensaje no se entrega. |
| `7` | `UNSUPPORTED` | El puente sync no está instalado o la acción no se publica. |
| `8` | `RATE_LIMITED` | La cuota o el rate limit de la acción se agotó. |
| `9` | `TIMEOUT` | La acción superó su timeout declarado. |

### Acciones de decisión

| Código | Acción | Efecto |
|---|---|---|
| `0` | `DELIVER` | Entrega al recipient actual. |
| `1` | `CANCEL_EVENT` | Cancela el evento de plataforma; no hay entrega. |
| `2` | `ERROR` | Error controlado; no hay entrega y se registra la razón. |

No existen `REDIRECT` ni `CHANNEL_REDIRECT`: el cambio de canal se expresa con la acción de host
`textformatter.channel.set` invocada mediante `sync_invoke("textformatter", "channel.set", ...)`.
El import dedicado `set_channel` se retiró del ABI v3 y no se conserva como alias (ADR-034).

### Scopes y propiedades v3

| Scope | Código | Propiedades |
|---|---|---|
| `MESSAGE` | `1` | `CONTENT` (`0x01`, string, RW), `CHANNEL` (`0x02`, string, RO), `DIRECTION` (`0x03`, string, RO), `TYPE` (`0x04`, string, RO), `LANG_SOURCE` (`0x05`, string, RW), `LANG_TARGET` (`0x06`, string, RW), `COLOR_MODE` (`0x07`, string, RW), `FORMAT_PAPI` (`0x08`, bool, RW), `TRANSLATE` (`0x09`, bool, RW). |
| `EMITTER` / `RECIPIENT` | `2` / `3` | `NAME` (`0x01`, string, RO), `UUID` (`0x02`, string, RO), `LANGUAGE` (`0x03`, string, RO). |
| `CHANNEL` | `4` | `NAME` (`0x01`, string, RO), `RATE` (`0x02`, i64, RO), `SEND_POLICY` (`0x03`, string, RO), `RECEIVE_POLICY` (`0x04`, string, RO). |
| `SERVER` | `5` | Reservado; sin propiedades en W1. |

Los ids son propios de v3. No se reutilizan `PROP_SOUNDS`, `PROP_PROCESSED` ni `PROP_ACTOR_WORLD`
de la VM v2; `TRANSLATE` es un booleano validado.

### TLV

Un valor se codifica como:

```text
[type:u8][length:u32 little-endian][payload]
```

| Tipo | Código | Payload |
|---|---|---|
| `NULL` | `0` | Vacío; ausencia explícita, distinta de string vacío. |
| `STRING` | `1` | UTF-8 estricto; se rechazan secuencias inválidas y surrogates sueltos. |
| `I64` | `2` | Exactamente 8 bytes little-endian. |
| `BOOL` | `3` | Un byte `0` o `1`. |
| `BYTES` | `4` | Bytes opacos. |
| `LIST` | `5` | Concatenación de valores TLV. |
| `MAP` | `6` | Concatenación de pares `[clave string][valor]`, en orden de inserción y sin claves duplicadas. |

`TlvCodec` copia defensivamente el payload y no trunca caracteres multibyte. El codec es único y
vive en `core-api` (`me.majhrs16.suite.api.iflow.TlvCodec`), compartido con `iflow-16` e
`iflow-32`; el contrato
de cable del puente sync está en `me.majhrs16.suite.api.sync.SyncBridgeCodec`.

### Límites

| Regla | Valor | Motivo |
|---|---|---|
| Memoria máxima | 256 páginas (16 MiB) | Acota el crecimiento lineal. |
| Sección `start` | denegada | Evita ejecución al instanciar. |
| Tamaño del artefacto | 4 MiB | Evita parsear artefactos desproporcionados. |
| Memorias por módulo | 1 | Excluye multi-memory hasta que el contrato lo defina. |

La validación acumula todos los incumplimientos en `ValidationResult.errors()`. Un módulo inválido
no se instancia: `instantiate(module, contract)` lanza `IllegalArgumentException`.

## Motor y host functions (W2)

`WasmPolicyEngine.evaluate(module, request)` crea una `PolicySession`, enlaza `PolicyHost` e invoca
`decide`. El resultado es un `PolicyOutcome` con la acción, el destino informativo, la razón y el
mensaje transformado.

- **Journal read-your-writes:** `write_property` actualiza el mensaje de trabajo y las lecturas
  posteriores ven el cambio. El `Message` original no se muta.
- **Decisión única:** la primera llamada a `decision` gana; la segunda devuelve `CONFLICT` y el
  outcome final es `ERROR`. Si no hay decisión, el outcome también es `ERROR` (deny-by-default).
- **Canal sin import dedicado:** el guest no tiene `set_channel`; el cambio de canal es la acción
  `textformatter.channel.set`, validada por `textformatter` y sujeta a la segunda fase de routing.
  No hay `REDIRECT` ni `CHANNEL_REDIRECT` en el guest.
- **Transformaciones:** `transform_apply` resuelve placeholders con el recipient original o detecta
  idioma; el resultado se escribe como TLV string en la memoria del guest.
- **Permisos:** `permission_check` responde `1`/`0`; los actores conocidos se resuelven por nombre
  contra emisor/recipient y el resto se representa como `Actor.unknown`.
- **Fallos:** cualquier error de carga, instanciación o ejecución se convierte en
  `PolicyOutcome.error(...)`; el host no recibe excepciones de un artefacto no confiable.

## Puente sync

Contrato en `docs/prompts/diseno/pipeline-sync-v1.md` §16.7. `sync_surface` y `sync_invoke` son
imports genéricos: no hay un import por acción. El payload y el contrato de cable son los mismos
que en las líneas VM (`TlvCodec` y `SyncBridgeCodec` de `core-api`), y los estados canónicos
(`OK`, `DENIED`, `UNSUPPORTED`, `INVALID_ARGUMENT`, `NOT_FOUND`, `CONFLICT`, `RATE_LIMITED`,
`TIMEOUT`, `HOST_FAILURE`) se proyectan al registro del ABI v3.

- **Identidad:** `Principal.Program(SHA-256)` con el hash verificado de `policy.wasm` que guarda
  `WasmPolicyRouter.reload()`. Sin hash verificado, `sync_invoke` devuelve `UNSUPPORTED`.
- **Bus:** `WasmPolicyEngine.syncBus(Supplier<SyncBus>)` se resuelve por invocación, así que el
  orden de activación entre `iflow-wasm` y `sync-bus` no importa. Sin bus, ambos imports devuelven
  `UNSUPPORTED`.
- **Despacho:** si el backend es un sink registrado se usa `SyncBus.invoke`; en cualquier otro caso
  `SyncBus.invokeHost` con el `HostActionContext` de la unidad. `textformatter` es el namespace del
  host y no un sink.
- **Mutación:** una acción que devuelve `Ok(Message)` actualiza el mensaje de trabajo de la sesión y
  el guest recibe `OK` con `result = null`. Una segunda mutación de canal en la misma unidad es
  `CONFLICT`, invalida la unidad, restaura el mensaje original y no se aplica.
- **Buffers:** la salida se escribe completa o devuelve `BUFFER_TOO_SMALL`; con `outCap >= 4` se
  escribe la longitud requerida en little-endian para reintentar.

## Integración con `Router` (W3)

`WasmPolicyRouter` es el backend que publica `iflow-wasm` y consume el hub `iflow`.

- Lee `<data>/config/iflow-wasm/policy.wasm`.
- Exige el SHA-256 del artefacto en `policy.sha256` o `policy.wasm.sha256`; si falta o no
  coincide, el backend queda **no disponible** y falla cerrado (`REJECT`). El manager ya verifica
  el SHA-256 del ZIP/JAR del paquete; este hash cubre la política que el usuario instala en el
  directorio de configuración.
- Valida el módulo con `WasmContract.policyV3()` antes de publicarlo.
- Observa `policy.wasm` y los sidecars con `WatchService`; al cambiar cualquiera, recarga con un
  debounce de 100 ms. Un artefacto nuevo inválido desactiva el backend hasta que se corrija.
- Mapea `DELIVER → LOG`, `CANCEL_EVENT → DROP` y `ERROR → REJECT`; el mensaje transformado del
  journal se devuelve en el `RouteOutcome`.
- Aplica las políticas de envío/recepción del canal y el rate limit de emisión, igual que los
  otros routers.

El hub publica `IflowBackend` con nombre `iflow-wasm`; si el artefacto no está disponible, el hub
puede aplicar `fallback-on-unavailable` y elegir otro motor.

## Uso actual

```java
var loader = new WasmModuleLoader();
WasmModule module = loader.load(Path.of("policy.wasm"));

ValidationResult check = loader.validate(module, WasmContract.policyV3());
if (!check.valid()) {
    throw new IllegalArgumentException(check.errors().toString());
}

// Sin imports: módulo mínimo de W2.
Instance instance = loader.instantiate(module, WasmContract.policyV3());
long[] result = loader.invoke(instance, "decide");

// Con host functions: el engine enlaza ImportValues por evaluación.
ImportValues imports = ImportValues.builder()
    .addFunction(readPropertyHostFunction)
    .build();
Instance connected = loader.instantiate(module, WasmContract.policyV3(), imports);

// Camino de alto nivel: sesión + host functions + decisión.
WasmPolicyEngine engine = new WasmPolicyEngine(loader);
PolicyOutcome outcome = engine.evaluate(module, PolicyRequest.of(
    message, emitter, recipient, channels));
if (outcome.delivered()) {
    deliver(outcome.message());
}
```

Cada llamada a `instantiate` crea una instancia Chicory nueva con su propia memoria lineal. La
memoria se instancia con `withMemoryLimits(initial, max)` y la sección `start` se controla con
`withStart(contract.allowStart())`.

## Reglas de diseño

1. **Sin WASI de sistema por defecto.** El guest no recibe filesystem, red, procesos ni entorno del
   host. Solo imports explícitos y capability-gated.
2. **Sin estado compartido entre instancias.** La persistencia, si se necesita, se modela como estado
   de host explícito.
3. **Artefacto verificable.** El contrato valida magic/version (vía Chicory), tamaño, límites de
   memoria, imports permitidos y firmas, exports requeridos y `start`; `WasmPolicyRouter` exige el
   SHA-256 del `.wasm` antes de cargarlo.
4. **Un ABI de host versionado.** No se replica el ABI `HOST` v2 de iFlow.
5. **Autoría multi-lenguaje.** Cualquier toolchain que produzca `.wasm` (Rust, C/C++, Zig,
   AssemblyScript, TinyGo, WAT) es válida; el servidor no ejecuta toolchains nativas arbitrarias.
6. **Una decisión por ejecución.** La segunda llamada a `decision` devuelve `CONFLICT` e
   invalida la unidad: se descarta la decisión y el journal provisionales, y no se entrega nada.

## Build

```bash
./gradlew :src:iflow-wasm:build
```

> **Validación:** `:src:iflow-wasm:build` pasa con JDK 21 y Chicory `1.4.0`. El lockfile está
> resuelto y `gradle/verification-metadata.xml` incluye la verificación SHA-256/SHA-512 de
> `asm-bom:9.8`, transitiva de Chicory. Los tests usan módulos binarios mínimos generados por
> `WasmTestModule` (sin toolchain WAT).

## Tests

```bash
./gradlew :src:iflow-wasm:test
```

Cobertura actual:

- `WasmModuleLoaderTest`: parseo, límites de tamaño/memoria, `start`, imports/exports obligatorios,
  firmas de imports y exports, instanciación con `ImportValues` e invocación de `decide`.
- `TlvCodecTest` (en `core-api`): round-trip de string/i64/bool/bytes/nulo, listas, mapas, prefijo,
  secuencia, distinción nulo vs string vacío, UTF-8 estricto, longitudes inválidas y copia
  defensiva.
- `SyncBridgeCodecTest` (en `core-api`): vectores de conformidad del cable del puente y mapeo
  neutral de valores y estados.
- `PolicySessionTest`: lectura/escritura de propiedades, journal read-your-writes, canales y
  permisos, transformaciones, decisión única y deny-by-default, logs acotados y conflicto de la
  segunda mutación de canal.
- `WasmPolicyEngineTest`: módulos binarios que llaman a `decision`, `write_property`,
  `transform_apply` y `sync_invoke`, incluyendo memoria lineal y data segments; rechazo del import
  retirado `set_channel`; mutación por el bus, `UNSUPPORTED` sin bus y mapeo de todos los estados.
- `IflowEngineParityTest`: matriz ejecutable W3.5; el motor v3 de referencia y el motor Wasm
  evalúan el mismo corpus de mensajes y producen la misma decisión, mensaje observable y metadatos
  TLV, incluido el conflicto de una segunda decisión.
- `SyncBridgeParityTest`: suite cruzada VM v3/Wasm de `SYNC_SURFACE`/`SYNC_INVOKE` con las mismas
  peticiones TLV, respuestas idénticas, los nueve estados de `SyncResult`, peticiones inválidas,
  límites de buffer y ausencia de puente.
- `IflowWasmActivatorTest`: registro del loader, contrato, router y backend; fallo cerrado sin
  artefacto.
- `WasmPolicyRouterTest`: hash correcto/ausente/incorrecto, mapeo de acciones, recarga explícita y
  recarga automática por `WatchService`.

Para añadir un caso de contrato, usa `WasmTestModule` para emitir el módulo binario y valida con
`WasmContract.policyV3()`; no se necesita un compilador Wasm en el build.

## Próximos pasos

1. Ejemplos en al menos dos lenguajes y guía de autoría (W4).
2. Añadir firma de autor (no solo integridad) si el modelo de confianza lo requiere.

## Relación con las líneas VM

- `iflow-16`: VM legacy de 16 bits y 64 KB, ISA/formato `.flow` v2 y ABI `HOST` v2.
- `iflow-32`: VM de 32 bits, ISA v3, `FLOWROM` v4 con ROM de programas y BIOS/XIP, MMU, scheduler y
  ABI `HOST` v3. Su contrato vigente vive en [`docs/prompts/diseno/iflow-32-contract.md`](../../../../docs/prompts/diseno/iflow-32-contract.md)
  y en ADR-047.
- `iflow-wasm`: este módulo. No hereda requisitos, ISA ni ABI de ninguna línea VM.

La convivencia y la selección de motor se resuelven con el hub `iflow` (ADR-032): los motores
publican `IflowBackend` y el hub elige uno solo según `config/iflow/config.yml`.
