# Estructura de Almacenamiento (Storage Layout)

> **Fuente de verdad.** Este documento define el layout canónico de disco de TextFormatter Suite:
> rutas, propiedad, precedencia y ciclo de vida. Si el código diverge, el código es el bug; no se
> añade un lector alternativo para acomodarlo.
>
> **Principio de agnosticismo.** Este documento define el layout, no el catálogo de módulos. Cada
> módulo es dueño de su directorio `config/<module>/`; el host/plataforma solo gestiona
> `config/suite/` y el Manager es dueño de `manager/`. Ningún módulo concreto, ruta de feature ni
> esquema de feature se enumera aquí: su especificación y su README son la autoridad.
>
> **Régimen pre-1.0 (ADR-034).** No hay rutas legacy, aliases, dobles lectores ni migraciones en
> runtime. Una ruta no canónica se ignora o se rechaza explícitamente. Todo `.yml` declara
> `config-version: 1.0` en la raíz, preferentemente al final; `plugin.yml` es la única excepción
> porque es formato propio de Bukkit.

---

## 1. Terminología: módulo vs submódulo

| Término | Definición | Directorio |
|---|---|---|
| **Módulo** | Aplicación con responsabilidad cohesiva, ciclo de vida propio y registro vía SPI (`ModuleDescriptor`). | `config/<module>/` |
| **Submódulo** | Especialización que extiende un módulo central y publica su propia capability. El padre lo descubre y queda inerte si este no está activo, pero no se exige como requisito de activación. | `config/<module>/` |

Reglas:

1. Un módulo declara `provide(Capability.of("<nombre>", ...))`.
2. Un submódulo declara `provide(...)` de su propia capability y **no** exige al padre: publica su
   puerto neutral y el padre lo descubre. Solo declara `require(...)` cuando la dependencia es
   estructural e imposible de resolver por descubrimiento.
3. Cada módulo y submódulo es dueño de `config/<module>/config.yml` o de sus subarchivos.
4. El módulo padre solo coordina; no parsea la configuración de sus submódulos.

---

## 2. Layout canónico

```text
<data>/                                  ← data folder del plugin/mod
├── config/
│   ├── suite/                           ← configuración global del host
│   │   ├── config.yml
│   │   ├── commands.yml
│   │   └── messages.yml
│   └── <module>/                        ← configuración propiedad del módulo
│       ├── config.yml
│       └── <subarchivo>.yml
│
├── manager/                             ← estado del Manager (ADR-027)
│   ├── repo.yml
│   ├── runtime/
│   └── library/
│       ├── packages/<packageId>/<version>/...
│       ├── dependencies/<dependencyId>/<version>/...
│       ├── status
│       ├── cache/
│       │   ├── downloads/<sha256>/
│       │   └── operations/<operationId>.json
│       ├── journal/<operationId>.log
│       ├── backup/<operationId>/
│       ├── trash/<operationId>/
│       ├── lists/
│       └── tmp/<operationId>/
│
├── storage.yml                          ← estado del host (UUID → idioma)
└── suite.log                            ← log de la suite
```

No existe `config/manager/`, `manager/config/`, `modules/` ni un `config.yml` plano en la raíz del
data folder. Tampoco existe una ruta central por feature ni una tabla de rutas de módulos: cada
módulo usa su propio directorio.

---

## 3. Configuración global del host

### 3.1 `config/suite/config.yml`

Dueño: el host (`ConfigLoader` → `HostConfig`).

```yaml
quick-look: true
general:
  language: en
iflow:
  engine:
    parallel: false
sonido:
  enabled: true
chat:
  claim-mode: CANCEL_EVENT        # CANCEL_EVENT | CLEAR_RECIPIENTS | NONE
  log-to-console: true
repositories:
  - name: official
    url: https://github.com/majhrs16-official/TextFormatter-Suite/releases
    type: github
    enabled: true
module-allowlist: []
config-version: 1.0
```

`iflow.engine.kind` no existe. La selección de motor pertenece al módulo que la posee, no al host.
`iflow.engine.parallel` es una opción del pipeline, no un selector de motor.

### 3.2 `config/suite/commands.yml`

Dueño: `suite-runtime` (`CommandRootConfig`).

```yaml
root: [suite]
aliases:
  - [txf]
config-version: 1.0
```

Solo `root` y `aliases`. `base-name`, `actions` y `commands` están retirados y se ignoran.

### 3.3 `config/suite/messages.yml`

Dueño: el adaptador de plataforma (`MessagesConfig`). Contiene los strings de UI de los comandos y
prefijos; no pertenece al core ni a módulos compartidos.

---

## 4. Configuración de módulos

### 4.1 Regla general

- Cada módulo carga su propia configuración desde `config/<module>/` al activarse.
- `config/<module>/config.yml` es el archivo principal. Los subarchivos usan
  `config/<module>/<nombre>.yml` y los declara el módulo dueño.
- El host no parsea la configuración de módulos y no mantiene un catálogo central de rutas.
- El esquema, las claves, los defaults y la validación viven en la especificación y el README del
  módulo. Este documento no duplica esquemas de feature.
- Un archivo ausente o inválido se resuelve según el contrato del módulo: fallo explícito o valor
  por defecto declarado. No hay fallback a una ruta distinta ni lectura de un esquema viejo.

### 4.2 Propiedad y aislamiento

- Un módulo no escribe en `config/suite/` ni en el directorio de otro módulo.
- Un módulo no parsea la configuración de sus submódulos.
- Un submódulo tiene su propio directorio `config/<module>/`; el padre solo lo descubre.
- La configuración no se usa como almacén de estado. El estado persistente que no sea configuración
  se declara en la especificación del módulo y no se mezcla con `config/`.

---

## 5. Datos persistentes y logs

| Ruta | Dueño | Contenido |
|---|---|---|
| `<data>/storage.yml` | `suite-runtime` (`YamlUserLanguageStore`) | Idioma por UUID. Lectura por `lastModified`; escritura atómica (temp + move). |
| `<data>/suite.log` | `logger` | Log de la suite. |
| `<data>/manager/library/` | Manager | Estado, artefactos, caché, journal, backup y trash de paquetes. |

Los datos persistentes de un módulo que no sean configuración se declaran en su especificación. No
se usan rutas centrales de datos por feature ni se escriben datos de módulos dentro de `config/`.

---

## 6. Manager

El Manager no usa `modules/` ni un `status` en la raíz. Su layout es el de ADR-027:

- `manager/repo.yml`: fuentes de paquetes.
- `manager/library/status`: única fuente de verdad del estado local.
- `manager/library/packages/<packageId>/<version>/`: artefactos instalados.
- `manager/library/dependencies/<dependencyId>/<version>/`: dependencias compartidas.
- `manager/library/cache/downloads/<sha256>/`: caché content-addressed.
- `manager/library/journal/<operationId>.log`: journal durable del commit.
- `manager/library/backup/<operationId>/` y `trash/<operationId>/`: recuperación y retirada.
- `manager/runtime/`: estado de ejecución del Manager.

El commit de archivos es la única etapa con rollback automático; un fallo de activación no revierte
la instalación (ADR-027).

---

## 7. Ciclo de vida

### 7.1 Arranque

1. El adaptador de plataforma resuelve `<data>` e instala solo los defaults del host que falten.
2. El host carga `config/suite/config.yml`, `commands.yml` y `messages.yml`.
3. El runtime descubre módulos y resuelve el grafo de dependencias.
4. Cada módulo resuelve y carga `config/<module>/` cuando se activa.
5. Un módulo que publique un hub o selector de backend lo resuelve desde su propia configuración;
   el host no conoce esa selección.

### 7.2 Recarga

El comando `reload` bajo la raíz configurable (`<root> reload`) cierra el runtime, vuelve a resolver
el grafo y reconstruye el estado desde disco. Los archivos son la fuente de verdad; no hay estado de
configuración paralelo en memoria.

### 7.3 Presets

El módulo de presets aplica el layout canónico y recarga los módulos activos. No escribe en rutas
legacy ni en `config/manager/`.

---

## 8. Convenciones de nombres

| Elemento | Convención | Ejemplo |
|---|---|---|
| Directorio de módulo/submódulo | `kebab-case`, igual al id del módulo | `<module>` |
| Config principal | `config.yml` | `config/<module>/config.yml` |
| Subarchivo de módulo | `<nombre>.yml` | `config/<module>/<nombre>.yml` |
| JAR de módulo | `<module>-<version>.jar` | `<module>-1.0.0.jar` |
| `config-version` | `1.0` | al final del YAML |

---

## 9. Validación y `config-version`

- Todo `.yml` declara `config-version: 1.0` en la raíz, preferentemente al final.
- Si falta o no coincide, el parser falla con:
  `version de configuracion no identificada (archivo editado o corrupto?)`.
- `plugin.yml` queda excluido.
- Los campos desconocidos se ignoran; los valores faltantes usan defaults. Un cambio de esquema se
  aplica reescribiendo la configuración en el mismo cambio, no con un lector del esquema viejo.
- Cada módulo valida su propio archivo al activarse. Un error se registra y degrada la config, pero
  no se acepta una ruta o un esquema no canónico como fallback.

> **Estado de implementación.** El reset de versiones, la adición de `config-version` y la
> eliminación de los lectores legacy están rastreados en `PLAN.md` (P0.2/P0.3). Este documento fija
> el contrato; mientras esas tareas no cierren, el código puede seguir divergiendo y esa divergencia
> es deuda P0, no una excepción del layout.

---

## 10. Frontera de implementación

- `HostPaths` resuelve solo las rutas del host (`config/suite/`).
- `ModuleContext.configDir()` entrega al módulo su directorio `config/<module>/`; el módulo resuelve
  sus subarchivos.
- `DefaultConfigInstaller` instala defaults del host. Cada módulo instala y valida los suyos.
- No existe un lector central de configuración de módulos ni una lista de rutas de features en el
  host.
