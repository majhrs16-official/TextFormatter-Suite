# sync-velocity-proxy

Rol proxy de la federación Velocity (ADR-039), desplegable en `host-velocity`.
No importa SDK de Velocity ni de plataforma: consume los puertos neutrales
`VelocityProxyTransport`, `VelocityBackendTransport`/`VelocityWorldDirectory` y
los motores/configuración de `sync-velocity-core`.

## Contenido

- `SyncVelocityProxyActivator`: instala `defaults/config.yml` si falta, valida
  `config/sync-velocity-proxy/config.yml` y el secreto (`secret-env` o
  `secret-file`, exactamente uno), exige el servicio `VelocityProxyTransport`
  y publica `VelocityProxyEngine` y `VelocityMetrics`; un fallo de
  configuración/seguridad/servicio falla la activación explícitamente y libera
  recursos. `stop()`/onRelease cierran motor y secreto.
- `SyncVelocityProxyModule`: descriptor `1.0.0`, contrato `1.0.0`, JVM 17+,
  provee la capacidad `velocity-proxy`.
- Configuración por defecto: `config-version: 1.0`, `security.secret-env`,
  `clock-skew`, `handshake-timeout`, `world-query-timeout`, `routes` exactas
  (`server` y `world` opcional), `retry`, `dedup`, `results` y `queues` acotadas.

## Pruebas

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew :src:sync-velocity-proxy:build --no-daemon
```

La configuración y los motores proxy/backend están cubiertos por los tests de
`sync-velocity-core` (`VelocityConfigTest`, `VelocityEnginesTest`). El E2E real
en Velocity se ejecuta después de `1.0.0`.
