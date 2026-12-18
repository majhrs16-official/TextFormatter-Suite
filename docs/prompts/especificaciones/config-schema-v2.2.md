# Config schema — contrato del editor (base 1.0)

> **Estado:** vigente para el Web Editor. **Autoridad:** contrato de import/export del editor. Si
> contradice un ADR aceptado, prevalece el ADR y este documento se corrige. **Ámbito:** proyecto
> portable del editor y su correspondencia con el layout de runtime. **Obligatoriedad:** las reglas
> de «Round-trip» y de correspondencia son normativas; los ejemplos son ilustrativos.
>
> **Agnóstico al catálogo de módulos.** Este documento no enumera módulos, archivos de feature ni
> rutas de módulos concretos. Cada módulo declara su mapping editor → runtime y su schema en su
> metadata o especificación; el editor los consume. Una tabla central de módulos sería un segundo
> catálogo y queda prohibida.
>
> El sufijo `v2.2` del nombre del archivo identifica la revisión del schema del editor, no una
> versión publicada de la suite. `1.0.0` es la etiqueta de release de la base y `1.0` la versión de
> los esquemas YAML.

## 1. Proyecto del editor vs layout de runtime

El editor trabaja con un **proyecto portable** (`textformatter-suite.zip`). Ese ZIP **no es** el
layout de disco del runtime: es un artefacto de import/export. El layout canónico de runtime está
en `docs/prompts/diseno/storage.md`.

### 1.1 Archivos del host

| Archivo del proyecto | Destino canónico en runtime | Dueño |
|---|---|---|
| `config.yml` | `config/suite/config.yml` | `host` |
| `commands.yml` | `config/suite/commands.yml` | `suite-runtime` |
| `manifest.json` | No se copia al runtime; es metadata del proyecto | Editor |

### 1.2 Archivos de módulo

Cada módulo declara, como parte de su contrato:

- su `moduleId`;
- la ruta o rutas de origen en el proyecto del editor;
- el destino canónico `config/<moduleId>/...` en runtime;
- el identificador de su schema y su validador.

El editor no infiere el módulo por el nombre del archivo ni mantiene una lista de módulos. Un archivo
de módulo sin mapping declarado **no se materializa**; el export falla de forma explícita. El host no
parsea el ZIP ni las rutas planas del proyecto: el Manager/runtime materializa cada archivo en su
ruta canónica. Un proyecto con rutas no canónicas se rechaza; no se migra en runtime.

El runtime solo lee `config/<module>/...`. No existe una ruta central por feature ni un directorio
fuera de `config/<module>/`.

## 2. `config.yml` (claves del host)

```yaml
quick-look: true              # BOOLEAN (el host usa bool(); false-strings NO valen)
general:
  language: en                # 'en' | 'es' | 'pt' | 'auto'...
iflow:
  engine:
    parallel: false
sonido:
  enabled: true
chat:
  claim-mode: cancel-event     # cancel-event | clear-recipients | none
  log-to-console: true
repositories: []
module-allowlist: []
outputs:                       # LIST de "sync.<backend>"; ausente = heredar
  - sync.<backend>
outputs-parallel: true         # BOOLEAN; true = finalización en paralelo, false = secuencial
config-version: 1.0
```

`outputs` es una lista ordenada de cadenas `sync.<backend>`; el backend puede contener puntos. `sync`
es el único namespace válido; cualquier otro namespace es un error explícito. El motor resuelve cada
backend contra las etapas: `route` posee los backends iFlow, `format` los de traducción y `sync` los
sinks. Un backend sin dueño o con más de un dueño es un error explícito. Una lista vacía
(`outputs: []`) declara «sin salidas» y no se interpreta como «todas». Si la clave falta, el host
hereda el default del módulo: la etapa `sync` hace fan-out a todos los sinks. `outputs-parallel` solo
controla la finalización dentro de la etapa `sync`; `true` inicia todos los targets antes de esperar y
`false` espera cada uno. Un target sin el prefijo `sync.`, con segmentos vacíos o con un backend
desconocido o ambiguo es un error explícito de validación, nunca un skip silencioso.

`iflow.engine.kind` no forma parte de este contrato. La selección de motor pertenece a la
configuración del módulo que la posee; el host no la replica.

Reglas: claves opcionales, desconocidas ignoradas por el host (degradan). Defaults del editor =
`HostConfig.defaults()`: quick-look `true`, language `en`, parallel `false`, sonido `true`,
`outputs` ausente y `outputs-parallel` `true`.

## 3. Archivos de módulo

El editor no define aquí las claves de ningún módulo. Para cada archivo con mapping declarado:

- el esquema y la validación son del módulo dueño;
- el editor conserva los campos desconocidos y no reinterpreta el archivo;
- todo `.yml` exportado declara `config-version: 1.0` en la raíz;
- un archivo inválido según el schema del módulo es un issue bloqueante antes de exportar;
- el editor no escribe en `config/manager/`, `manager/config/`, `modules/` ni en la raíz plana del
  data folder.

## 4. `manifest.json`

```json
{
  "schema": "2.2",
  "suite-version": "1.0.0",
  "config-version": "1.0",
  "generated-at": "…",
  "capabilities": { "transforms": false },
  "validation": { "errors": 0, "warnings": 0, "blocking": false, "issues": [] }
}
```

## 5. Reglas de round-trip

1. El editor emite con su propio writer; su parser lo re-lee idéntico.
2. Los archivos del host deben ser parsables por el host en su ruta canónica. Los archivos de módulo
   deben ser parsables por el módulo dueño en `config/<module>/...`. Un YAML con `:` en templates debe
   citar el valor.
3. Import acepta cualquier proyecto exportado por este editor; campos faltantes = defaults; campos
   desconocidos se **conservan** (no se tiran).
4. Todo `.yml` exportado declara `config-version: 1.0`. Si falta, el runtime falla con
   `version de configuracion no identificada (archivo editado o corrupto?)`; el editor lo reporta
   como issue bloqueante antes de exportar.
5. El editor no escribe en `config/manager/`, `manager/config/`, `modules/` ni en la raíz plana del
   data folder.
6. Un archivo de módulo solo se exporta si su mapping `origen → config/<module>/...` está declarado.
   Sin mapping, el export falla explícitamente; no se adivina el módulo ni la ruta.
