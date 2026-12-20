# storage — YAML/JSON configuration persistence service

> **Purpose**: implement the neutral `storage-core` ports with strict YAML and
> JSON codecs, canonical module paths, explicit backend selection and atomic
> persistence. It publishes `StorageService` through the runtime.

---

## 1. Layout and backend selection

- Host settings stay on the host YAML contract under `config/suite/`.
- Each module owns `config/<module>/`; the active backend determines the
  extension: `.yml` for YAML and `.json` for JSON. A logical key such as
  `channels/chat.global` resolves to `config/textformatter/channels/chat.global.yml`
  or `.json` depending on the installation backend.
- `config/storage/config.yml` is the minimal bootstrap, always YAML and never
  self-dependent. It declares `backend: yaml|json` and `config-version: 1.0`.
  It is installed on first boot and an unknown backend fails explicitly.
- One backend is active per installation. Any file of the other backend under
  `config/<module>/` is rejected at open and on access; changing backend
  requires an explicit export/import to a new route and removing the old layout.
- `exportTo` writes every key to a new directory in the target format;
  `importFrom` accepts a single-format source and requires an empty destination,
  so nothing is silently overwritten.

## 2. Responsibilities

- **Strict codecs** — `YamlConfigCodec` uses SnakeYAML `SafeConstructor` with
  duplicate-key rejection and alias limits; `JsonConfigCodec` uses strict Gson
  parsing with duplicate-key, finite-number and trailing-content rejection.
- **Atomic persistence** — writes use a temporary sibling and an atomic move.
  Cached documents are replaced only after a successful decode or commit.
- **Conversion rules** — comments, anchors/aliases, tags, non-finite numbers and
  other non-portable values are rejected when targeting JSON. Suite-owned YAML
  defaults drop comments when converted to JSON; anchors/aliases and tags in
  defaults are still rejected.
- **Layout verification** — `DefaultStorageService.verifyLayout()` scans module
  directories and rejects mixed backends, reserved module ids and traversal.
- **Defaults integration** — `StorageDefaults` installs module defaults through
  the active backend; absent canonical files only are written.

## 3. Non-Responsibilities

- No feature schemas, section ownership or feature defaults.
- No legacy runtime migration or dual-format readers.
- No host `config/suite/` format change.

## 4. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `PluginLogger`, runtime SPI types |
| `storage-core` | Compile | Canonical model, `api.config`, ports |
| `org.yaml:snakeyaml:2.2` | Compile | Strict YAML codec |
| `com.google.code.gson:gson:2.11.0` | Compile | Strict JSON reader/writer |

## 5. Main Components

| Component | Role |
|-----------|------|
| `StorageBootstrap` | Installs and reads `config/storage/config.yml`, opens the service |
| `DefaultStorageService` | Active backend, module views, layout verification, close |
| `DefaultConfigStorage` | Key resolution, cache by file stamp, reload, atomic write, export/import |
| `YamlConfigCodec` / `JsonConfigCodec` | Strict codecs over `ConfigDocument` |
| `YamlOnlyConstructs` | Detects comments, anchors/aliases and tags in YAML source |
| `StoragePaths` | Module id and traversal-safe logical key validation |
| `StorageDefaults` | Converts bundled YAML defaults to the active backend |

## 6. Lifecycle

`StorageBootstrap.open(dataDir, logger)` installs the bootstrap default when
absent, verifies the layout and returns the service. `SuiteRuntime` registers
`StorageService`, first-boot defaults use the same service, modules resolve
`ConfigStorage` for their own id, and `StorageService.close()` runs after the
modules stop. Closing rejects further `module(...)` calls.

## 7. Verification

```bash
./gradlew :src:storage:test :src:suite-runtime:test --no-daemon
```
