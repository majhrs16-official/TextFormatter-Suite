# iflow — hub de selección de motores

`iflow` es el paquete que publica el `Router` estable del host y elige **un**
backend iFlow entre los instalados:

- `iflow-firewall` — motor de reglas SpEL legacy.
- `iflow-16` — VM propia legacy de 16 bits y 64 KB (ISA/formato v2).
- `iflow-32` — VM propia moderna de 32 bits (`FLOWROM` v4 con BIOS XIP separado por ADR-047, ISA v3, MMU, scheduler y HOST v3).
- `iflow-wasm` — políticas WebAssembly con Chicory.

El host no importa ninguno de esos paquetes. Solo consume `Router` y, para
diagnóstico, `IflowHub`.

## Configuración

Clave lógica `config` del módulo `iflow`; el backend activo decide la
extensión canónica:

```text
<data>/config/iflow/config.yml | config.json
```

```yaml
engine: iflow-firewall        # iflow-firewall | iflow-16 | iflow-32 | iflow-wasm
fallback-on-unavailable: true # usa el backend disponible según la prioridad explícita
```

Solo se aceptan los nombres canónicos. Si el documento falta o es ilegible se
usan `iflow-firewall` y `fallback-on-unavailable: true`; un documento presente
sin `config-version: 1.0` falla de forma explícita.

Las rutas `config/manager/iflow/config.yml` y `manager/config/iflow/config.yml`
son **incorrectas**. No son layouts legacy ni versiones alternativas; el
runtime y el instalador las ignoran, no las migran y no las eliminan.

## Contratos

| Tipo | Paquete | Rol |
|------|---------|-----|
| `Router` | `core-api` | Contrato que consume el host para enrutar mensajes |
| `IflowHub` | `core-api` | Fachada del hub: router activo, `router(backend)` por mensaje, backends disponibles y `reload()` |
| `IflowBackend` | `core-api` | Servicio que publica cada motor: nombre, router y disponibilidad |

Los motores publican `IflowBackend` en su `ModuleContext`:

```java
context.services().register(IflowBackend.class, backend);
```

El hub los descubre con `ServiceRegistry.findAll(IflowBackend.class)`. No crea
ni cierra motores: cada motor conserva la propiedad de sus recursos. Cuando un
motor se activa o desactiva, el hub se refresca con `ModuleActivatedEvent` y
`ModuleDeactivatedEvent`.

## Selección y fallback

1. Si el backend configurado está disponible, se selecciona.
2. Si no está disponible y `fallback-on-unavailable` es `true`, se selecciona
   el primer backend disponible según la prioridad explícita
   `iflow-firewall` → `iflow-16` → `iflow-wasm`, independiente del orden de
   registro. Nunca se hace fallback entre `iflow-16` e `iflow-32`: si el engine
   configurado es una de esas líneas, solo se usa esa línea o se falla.
3. Si no hay backend disponible, el hub no publica un router operativo: el
   pipeline del runtime queda sin motor y `IflowHub.router()` devuelve `null`.
   Las llamadas directas al hub fallan cerradas (`REJECT`).

Un mensaje puede sobrescribir el default con un target `sync.<backend>` cuyo
backend sea iFlow en `outputs` (`config/suite/config.yml` o
`Message.outputPlan()`). El hub resuelve el backend pedido con
`IflowHub.router(backend)`; si está instalado pero no disponible aplica el
fallback anterior cuando está habilitado. Un backend iFlow no disponible o dos
targets propios son un error explícito de la etapa `route`; un backend sin dueño
lo rechaza el motor antes de `MESSAGE_PRE`, nunca un skip silencioso.

## Integración con el runtime

El módulo publica `RouteStage` como `PipelineStage` y `IflowHub`/`Router` como
servicios. `SuiteRuntime` no conoce motores: solo ordena las etapas según la
lista `pipeline` de `config/suite/config.yml`. `RouteStage` resuelve el backend
por mensaje a través del hub y conserva el fail-closed cuando no hay ninguno.

## Build y tests

```bash
./gradlew :src:iflow:test
./gradlew :src:iflow:build checkArchitecture checkLocks
```

Tests actuales:

- `IflowConfigTest`: defaults, alias, documento inválido, backend JSON y normalización.
- `IflowHubTest`: registro del hub, refresco por eventos, fallback con prioridad
  explícita, fallo cerrado, delegación al backend activo y `router(backend)`.
- `RouteStageTest`: rate limit por emisión, decisión por destinatario, redirect
  único, conflicto de canal y selección/validación del backend `iflow.*`.
