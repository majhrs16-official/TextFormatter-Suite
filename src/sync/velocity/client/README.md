# sync-velocity-client

Rol backend de la federación Velocity (ADR-039). Paquete neutral (sin SDK de
plataforma): los hosts `host-bukkit`/`host-fabric` y sus paquetes
`sync-bukkit`/`sync-fabric` aportan `VelocityBackendTransport`,
`VelocityWorldDirectory` y el `MessageDispatch` del pipeline.

## Contenido

- `SyncVelocityClientActivator`: instala `defaults/config.yml` si falta, valida
  `config/sync-velocity-client/config.yml` y el secreto (`secret-env` o
  `secret-file`, exactamente uno), exige transporte, directorio de mundos y
  despacho, y publica el `SyncConnector` neutral `velocity`, `VelocityClientEngine`
  y `VelocityMetrics`. Un fallo explícito deja el paquete inactivo y cierra
  recursos; el sink lo arranca el `SyncBus` al descubrirlo.
- `SyncVelocityClientModule`: descriptor `1.0.0`, contrato `1.0.0`, JVM 17+,
  provee `sync-connector`.
- Motor: registro con reintentos, catálogo de mundos, dedup
  `(origin, remoteMessageId, targetWorld)`, cola acotada, despacho con
  `Direction.world`, `ACK` solo con `READY`, `failed==0`, `discarded==0` y
  `SyncResult.Ok` local exitoso, `NACK`/`RESULT`/`RESULT_ACK` explícitos y
  transición a `DOWN` al parar o perder el proxy.
- Adaptadores de host: `BukkitVelocityTransport`/`BukkitVelocityWorldDirectory`
  (plugin-message `textformatter:velocity-sync`) y
  `FabricVelocityTransport`/`FabricVelocityWorldDirectory` (custom payload del
  mismo canal).

## Pruebas

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew :src:sync-velocity-client:build :src:sync-bukkit:test :src:sync-fabric:test --no-daemon
```

La configuración y los motores están cubiertos por `VelocityConfigTest` y
`VelocityEnginesTest` en `sync-velocity-core`; los adaptadores Bukkit tienen
tests de transporte/directorio. El E2E real en Paper/Fabric se ejecuta después
de `1.0.0`. El reinicio del receptor pierde la dedup en memoria (límite
documentado de v1, no exactly-once entre reinicios).
