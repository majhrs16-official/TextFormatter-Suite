# Configuración y almacenamiento modular — `storage-core` y `storage`

> **Estado:** diseño aprobado (2026-12-19), sin implementar. ADR-044 y ADR-021. ACLARACIÓN:
> `storage-core` es contrato neutral; `storage` es el módulo de servicio de persistencia. No se
> llaman `config-storage` ni se convierten en dueños del esquema de cada módulo.

## Responsabilidades

- `storage-core`: modelo canónico de datos de configuración, secciones, esquemas, validación,
  contratos de lectura/escritura/recarga y puertos de persistencia. Sin YAML, JSON ni plataforma.
- `storage`: implementación del servicio de almacenamiento, selección de backend YAML/JSON,
  resolución de rutas canónicas y ciclo de vida. Publica el servicio consumido por el runtime.
- Cada módulo sigue declarando su sección, defaults, esquema, validador y recarga según ADR-021.
- El runtime compone; el módulo no conoce el formato de archivo.

## Layout y fuente de verdad

- Rutas canónicas: `config/suite/` para host y `config/<module>/` para cada módulo.
- Un backend activo por instalación. `config/storage/config.yml` es bootstrap mínimo para elegir el
  backend; no puede depender de leer su propia elección en JSON.
- Una sola fuente de verdad por sección. No hay lectura dual YAML/JSON ni migración en runtime.
- Cambio de backend: export/import explícito a ruta nueva o rechazo si quedan archivos en el layout
  anterior. Nunca se sobrescribe configuración existente.
- JSON no representa comentarios, anclas ni etiquetas YAML: lo no representable se rechaza con error
  explícito; no se degrada silenciosamente.
- Valores ausentes, inválidos, versión de configuración incorrecta o backend desconocido fallan de
  forma explícita. La configuración persistida no se borra al desregistrar un módulo.

## Criterios de aceptación

Tests de: misma sección en YAML y JSON con resultado canónico equivalente; rechazo de constructos no
representables; backend desconocido/archivo inválido; ausencia de doble lector; ruta
`config/<module>/` canónica; recarga atómica; conservación de secciones al desregistrar; bootstrap
`config/storage/config.yml`; cambio explícito sin migración silenciosa.
