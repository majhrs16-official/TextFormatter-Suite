# Architecture Decision Records

This page does not duplicate the ADRs. The canonical, versioned record is
[`docs/workdir/ADR.md`](../workdir/ADR.md). If this wiki and the ADR disagree,
the ADR wins.

## Current decision set

The decisions below are summarised only to help navigation. Read the linked
document before changing architecture, contracts or configuration.

| ADR | Subject | Current effect |
|-----|---------|----------------|
| ADR-021 | Registrable hierarchical config and commands | Modules register relative command paths through `ModuleContext`; `commands.yml` declares only the root. |
| ADR-022 | Relocatable command root | The root can change with `commands.yml`; the platform reports `RESTART_REQUIRED` when it cannot unregister the old root. |
| ADR-023 | C compiler for the iFlow VM | Compiler work depends on the VM and toolchain gates; it is not part of the 1.0.0 base. |
| ADR-024 | Neutral rich-render port | Adventure remains a host API boundary; modules do not ship a second Adventure. |
| ADR-025 | Thin adapters over `SuiteRuntime` | Spigot and Fabric adapters delegate lifecycle and commands to the runtime. |
| ADR-026 | Hot upgrade, leaks and dependency limits | Deactivation must be clean; leaked resources make the module `RESTART_REQUIRED`. |
| ADR-027 | Staged install and failure semantics | Acquisition, journaled file commit and runtime activation are separate; activation failure does not roll back installed files. |
| ADR-028 | `<regex>` template tag | TextFormatter supports the tag under the ADR-028 constraints. |
| ADR-029 | Reproducible distribution and third-party boundary | Immutable ZIPs, `.sha256`, `packages.list`, `SHA256SUMS`; shared dependencies are `DEPENDENCY` packages. |
| ADR-030 | Presets by command | `presets list` and `presets apply` exist; applying a preset reloads active modules in dependency order. |
| ADR-031 | iFlow policy contract v3 | Defines the VM/Wasm policy contract and fail-closed routing. |
| ADR-032 | `iflow` hub | The `iflow-firewall`, `iflow-16`, `iflow-32` and `iflow-wasm` backends coexist; the hub selects exactly one and publishes `IflowHub` without crossing VM lines on fallback. |
| ADR-033 | Wasm router, artifact SHA-256 and hot reload | Wasm requires a pinned module and reloads when the pin changes. |
| ADR-034 | Pre-1.0 regime | `1.0.0` is the integrated base, `1.0` is the YAML schema; no legacy readers, aliases or runtime migrations. |
| ADR-035 | `CoreTranslator` as an independent legacy module | Bukkit-only PlaceholderAPI expansion; deprecated and maintained, not a compatibility shim. |
| ADR-036 | Configurable sequential pipeline, optional features and per-message outputs | Pipeline stages, neutral feature contracts and `sync` outputs; no stage requires another feature. |
| ADR-037 | 32-bit machine, ISA and `HOST` v3 contract | Defines `iflow-32`: 32-bit address space, paged MMU, MMIO, scheduler and `HOST` v3. |
| ADR-038 | Two separate lines: `iflow-16` and `iflow-32` | `iflow-16` is the supported 16-bit v2 line; `iflow-32` is the active 32-bit v3 line. The hub selects one and never falls back across lines. |
| ADR-039 | Velocity federation | `host-velocity`, `sync-velocity-proxy` and `sync-velocity-client` replace the old Velocity sink; neutral ports, lossless codec, strict protocol/security and backend adapters in Bukkit/Fabric. |
| ADR-040 | VM blocks and suite isolation | Hardware blocks of `iflow-16`/`iflow-32` do not import suite runtime types; raw hardware contracts are tested separately. |
| ADR-041 | Separate BIOS and program ROM with XIP | Design decision implemented for `iflow-32` by ADR-047: immutable BIOS XIP window separated from data-only program ROM. |
| ADR-042 | Embedded bootstrap and host updates | Host JAR embeds a minimal manager seed; installed manager wins with hash/state validation; manager/host updates require `RESTART_REQUIRED`. |
| ADR-043 | Host/sync names and `/src` taxonomy | Modules are grouped under `core`, `manager`, `host`, `sync`, `packages`, `tools` and `harness`; hosts use `host-*` names. |
| ADR-044 | `storage-core` and `storage` | Neutral config contract plus strict YAML/JSON storage backend, canonical paths, atomic writes and rejection of mixed layouts. |
| ADR-045 | Generic sync ingress, origin and anti-echo | `MessageOrigin` travels through `route -> format -> sync`; terminal stage excludes origin sink, forces local delivery and deduplicates by origin/capability. |
| ADR-046 | Consolidation before new features | New features require accepted ADR/plan; agentic audit does not mix with human AUD-1/AUD-2 and E2E stays post-`1.0.0`. |
| ADR-047 | Frozen BIOS/XIP and `FLOWROM` v4 in `iflow-32` | Program ROM is read-only/non-executable; BIOS XIP is R/X supervisor/immutable; v3 rejected; MMU, XIP, coherence and tests frozen. |

## Precedence

1. Accepted ADRs in [`docs/workdir/ADR.md`](../workdir/ADR.md).
2. Current specifications in [`docs/prompts/`](../prompts/), in particular `especificaciones/`
   and the delegated contracts under `diseno/`.
3. Real code and tests as evidence, never as authority to override an ADR.
4. `PLAN.md` for operational status.
5. This wiki for user-facing explanations.

Historical ADR text remains in the canonical file with its status and
supersession notes. This wiki does not keep a second copy.
