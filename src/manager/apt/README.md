# manager-apt — Repositories, Resolution & Installer Facade

> **Purpose**: Provides the remote (apt-style) half of the module manager:
> refreshes repository indexes, resolves dependency plans, downloads packages
> and delegates installation to `manager-core`. Exposes `ManagerFacade`, the
> single entry point used by the platform hosts and `PackageRuntime`.

---

## 1. Responsibilities

- **Repositories** — `RepositoryManager` refreshes every configured repository,
  caches its index and answers `findCandidates(name, versionConstraint, channel)`
  and `getAllAvailablePackages()`; `loadCachedIndexes()` works offline.
  Remote repositories and package URLs require HTTPS and must share origin
  with the index; `file://` is accepted only for `LOCAL` repositories and local
  package paths must stay inside the repository directory. Package signing is
  out of scope per ADR-029.
- **Dependency resolution** — `DependencyResolver` builds a `ResolutionPlan` for
  `resolveInstall`, `resolveUpgrade` and `resolveFixBroken`: version constraints,
  conflicts, cycles, incompatibilities and topological order, with steps typed
  `INSTALL`, `UPGRADE`, `REMOVE` or `DOWNGRADE`.
- **Stage-1 cache** — `PackageCache` stores verified artifacts by SHA-256 under
  `library/cache/downloads/<sha256>/`, resumes incomplete `.part` files with
  HTTP `Range`, writes `library/cache/operations/<operationId>.json` with
  `PENDING`/`COMPLETE`, and never treats an unverified file as complete.
- **Batch installation** — `AptInstaller` downloads and verifies every artifact
  before mutating the installed store, then delegates one
  `PackageInstaller.installBatch(...)` call. A download failure leaves the
  installation untouched and can be resumed or cleaned with `cache clean`.
- **Activation is separate** — `AptInstaller.upgrade()` only commits files and
  `library/status`; `suite-runtime` activates the committed modules afterwards.
  There is no runtime veto, no `keepBoth`, and no automatic file rollback after
  the status commit.
- **Unified API** — `ManagerFacade` wires the database, repositories, resolver and
  installer, and exposes `repoUpdate`, `repoInstall`, `repoUpgrade`,
  `repoFixBroken`, `repoRemove`, `cacheClean`, `packageInstall/List/Remove/
  Files/Verify` and `checkUpdates`.

---

## 2. Non-Responsibilities

- **No ZIP extraction or file database** — `manager-core` owns both.
- **No module lifecycle** — `suite-runtime` loads, activates, upgrades and
  unloads modules. The manager only commits files and status; the runtime
  observes the committed result.
- **No package format or parser definitions** — `manager-spi` defines them.
- **No platform wiring** — `host-bukkit`/`host-fabric` construct `SuiteRuntime`;
  `ManagerBootstrap` selects installed manager packages or the embedded seed.

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `PluginLogger` and base domain types |
| `manager-spi` | Compile | Manifests, repository config, versions, package metadata |
| `manager-core` | Compile | `PackageInstaller`, `LocalPackageDatabase`, `PackageJournal` |
| `gson`, `okhttp` | Compile | Repository/index HTTP and JSON; bundled in `moduleFatJar` for seed/package isolation |

`manager-apt` no longer depends on `kernel`: discovery by classpath was removed
in F7.

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `suite-runtime` | `ManagerBootstrap` loads this package through `PackageManagerProvider`; `PackageRuntime` drives package operations |
| `host-bukkit` / `host-fabric` | Indirectly through `SuiteRuntime` |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `ManagerFacade` | `PackageManager` implementation: repo + package operations and updates |
| `ManagerFacadeProvider` | `META-INF/services` provider discovered by `ManagerBootstrap` |
| `RepositoryManager` | Index refresh/cache and candidate selection (`UpdateResult`, `PackageCandidate`) |
| `DependencyResolver` | Install/upgrade/fix-broken plans (`ResolutionPlan`, `PlanStep`, `ResolutionIssue`) |
| `AptInstaller` | Stage-1 download/cache, batch commit and cache cleanup |
| `PackageCache` | Content-addressed downloads, resumable partials and manifests |

---

## 6. Data Flow

```
repo.yml ──► RepositoryManager.updateAll() ──► cached index
                                   │
                                   ▼
                    DependencyResolver.resolve*()
                                   │  ResolutionPlan (INSTALL/UPGRADE/REMOVE/DOWNGRADE)
                                   ▼
                    AptInstaller ──► PackageCache (download + SHA-256)
                                   │  all artifacts verified before mutation
                                   ▼
                    PackageInstaller.installBatch(...) (manager-core)
                                   │  journal → files → status commit
                                   ▼
                    LocalPackageDatabase + PackageJournal
                                   │
                                   ▼
                    suite-runtime activates the committed packages
                       │ success                 │ failure
                       ▼                         ▼
                     ACTIVE            ACTIVATION_FAILED / RESTART_REQUIRED
                                       (files stay installed)
```

The package-level outcome is persisted in `manager/runtime/modules.status` under
`package:<name>`; each module also keeps its own `moduleId` entry.

---

## 7. Entry Points

- `ManagerFacadeProvider.create(...)` → `ManagerFacade`
- `ManagerFacade.initialize()`
- `ManagerFacade.repoUpdate()` / `repoInstall(...)` / `repoUpgrade()` /
  `repoFixBroken()` / `repoRemove(...)` / `cacheClean()`
- `ManagerFacade.packageInstall(...)` / `packageRemove(...)` / `packageVerify(...)`
- `ManagerFacade.checkUpdates()`

---

## 8. Exploration Path

```
1. ManagerFacade.java            → Unified API
2. RepositoryManager.java        → Index refresh, cache and candidates
3. DependencyResolver.java       → Resolution plans
4. AptInstaller.java             → Stage-1 download + batch commit
5. PackageCache.java             → Content-addressed cache and resume
```

---

## 9. Related Modules

- [manager-spi](../spi/README.md) — Manifests, repository config and package metadata
- [manager-core](../core/README.md) — Local installer and package database
- [ModuleHost](../../core/runtime/src/main/java/me/majhrs16/suite/runtime/ModuleHost.java) — Live module lifecycle and hot upgrades
- [host-bukkit](../../host/bukkit/README.md) — Runs `SuiteRuntime`
- [host-fabric](../../host/fabric/README.md) — Runs `SuiteRuntime`
