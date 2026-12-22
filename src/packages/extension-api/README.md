# extension-api — Extension System API

> **Purpose**: Defines the extension system for third-party plugins/mods to extend TextFormatter Suite functionality.

---

## 1. Responsibilities

- **Extension contract** — `Extension` interface: `onEnable()`, `onDisable()`, `getMetadata()`
- **Extension context** — `ExtensionContext` provides neutral ports (`MessageDispatch`, `PermissionChecker`, `ActorDirectory`) and suite services
- **Extension module base** — `ExtensionModule` connects `Extension` to the suite `ModuleActivator` lifecycle
- **Extension metadata** — `ExtensionMetadata` (id, version, dependencies, author)
- **Extension configuration** — `ExtensionConfig` for per-extension settings

---

## 2. Non-Responsibilities

- **No parallel loader** — `ModuleHost` discovers and manages extension JARs through `META-INF/services/me.majhrs16.suite.api.runtime.ModuleActivator`
- **No platform-specific code** — pure Java

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `MessageDispatch`, `PermissionChecker`, `ActorDirectory`, `ChannelRegistry`, `TranslationService` |
| `storage-core` | Compile | `ConfigStorage` for per-extension `config` documents |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `example-extension` | Example implementation |
| `suite-runtime` | Loads extension JARs as ordinary `ModuleHost` modules |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `Extension` | Interface: `onEnable(ctx)`, `onDisable()`, `getMetadata()` |
| `ExtensionContext` | Provides: neutral dispatch/permissions/actors, storage-backed config, logger, channels, translation |
| `ExtensionModule` | Base class that maps `Extension` onto `ModuleActivator` and builds `ExtensionContext` from `ModuleContext` |
| `ExtensionMetadata` | Extension descriptor: id, version, dependencies |
| `ExtensionConfig` | Per-extension configuration |

---

## 6. Data Flow

```text
Platform adapter discovers extension JARs
         ↓
ModuleHost.activate(extension.jar) → ServiceLoader finds ModuleActivator
         ↓
ExtensionModule.descriptor() → ModuleDescriptor (id, deps, capabilities)
         ↓
ExtensionModule.start(ModuleContext) → ExtensionModule builds ExtensionContext
         ↓
Extension.onEnable(context) → registers listeners, commands, services
         ↓
Extension active; stop() calls onDisable() and clears context state
```

---

## 7. Entry Points

| Entry Point | Location | Called By |
|-------------|----------|-----------|
| `ExtensionModule.start()` | `ExtensionModule.java` | `ModuleHost` through `ModuleActivator` |
| `Extension.onEnable()` | `Extension.java` | `ExtensionModule.start()` |

---

## 8. Extension Points

| Extension Point | How to Extend |
|-----------------|---------------|
| Custom extension | Extend `ExtensionModule`, implement `Extension`, and declare the subclass in `META-INF/services/me.majhrs16.suite.api.runtime.ModuleActivator` |
| Custom services | Use `ExtensionContext.dispatchMessage`, `permissions`, `actors`, `channels` |
| Custom config | Define `ExtensionConfig` schema; `loadConfig`/`saveConfig` use module storage key `config` with `config-version: 1.0` |

---

## 9. Exploration Path

```
1. Extension.java                 → Extension interface
2. ExtensionContext.java          → Context provided to extensions
3. ExtensionModule.java           → ModuleActivator bridge and context wiring
4. ExtensionMetadata.java         → Metadata model
5. ExtensionConfig.java           → Config model
```

---

## 10. Related Modules

- [core-api](../../core/api/README.md) — Base module concepts
- [example-extension](../../harness/example-extension/README.md) — Example implementation
- [host-bukkit](../../host/bukkit/README.md) / [host-fabric](../../host/fabric/README.md) — Bind the neutral ports to platform implementations