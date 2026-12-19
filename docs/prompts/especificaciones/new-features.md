# Visión arquitectónica y evolución de TextFormatter Suite

**Estado:** Documento de visión y propuestas arquitectónicas.
**Propósito:** Consolidar las ideas de evolución de TextFormatter, explicar sus relaciones y establecer la dirección arquitectónica que se pretende alcanzar.

Este documento reúne propuestas arquitectónicas, ideas de expansión, decisiones previamente aclaradas y direcciones de investigación para TextFormatter Suite.

No representa una autorización de implementación ni declara que todas las propuestas estén aprobadas. Su objetivo es preservar íntegramente la intención arquitectónica, explicar las razones detrás de cada idea y establecer el contexto necesario para evaluar su viabilidad.

Las propuestas deben interpretarse según su naturaleza: algunas representan objetivos arquitectónicos, otras requieren investigación y algunas documentan decisiones que ya fueron tomadas, incluyendo iniciativas descartadas.

---

# 1. Filosofía: consolidar antes de expandir

La prioridad fundamental de TextFormatter debe ser consolidar la infraestructura existente antes de continuar incorporando funcionalidades nuevas.

La suite debe construirse sobre un terreno confiable, no sobre una estructura pastosa que acumule funcionalidades sin haber terminado de integrarlas.

Esto implica distinguir entre dos actividades:

- **Expansión:** incorporar nuevos módulos, capacidades, plataformas, funcionalidades o dominios.
- **Consolidación:** asegurar que los módulos existentes estén completos, correctamente integrados, estables, coherentes y preparados para funcionar conjuntamente.

La segunda debe preceder a la primera cuando existan deficiencias estructurales que comprometan la confiabilidad de la suite.

No basta con que cada módulo compile o supere sus pruebas unitarias. También debe comprobarse que:

- Cumpla íntegramente su responsabilidad.
- No contenga stubs, no-ops o implementaciones ficticias.
- Sus contratos sean coherentes con los demás módulos.
- Su arquitectura no esté duplicada innecesariamente.
- Sus funcionalidades sean utilizables desde las interfaces previstas.
- Su comportamiento sea estable bajo cargas elevadas.
- Su integración con el resto de la suite sea real y verificable.
- Su configuración, instalación, actualización y desinstalación funcionen correctamente.

La consolidación debe considerarse una condición permanente del desarrollo, no una fase que se ejecuta una sola vez.

## 1.1. Filosofía como normativa del proyecto

`philosophy.md` debe contener los principios generales que gobiernan el desarrollo de la suite.

Es importante que no se convierta en un duplicado de las especificaciones técnicas, ADR o documentación de módulos. Su función es establecer criterios de razonamiento y desarrollo aplicables transversalmente.

Debe evaluarse si necesita ampliar sus reglas para cubrir:

- Casos límite arquitectónicos.
- Responsabilidades y separación de dominios.
- Criterios de completitud.
- Gestión de deuda técnica.
- Integridad de contratos.
- Reglas de compatibilidad.
- Calidad de implementación.
- Pruebas de regresión.
- Documentación y mantenimiento.
- Criterios para introducir dependencias.
- Condiciones para declarar una funcionalidad terminada.
- Criterios generales de diseño y desarrollo.
- Prácticas y convenciones que deban respetarse transversalmente.

La filosofía debe ayudar a decidir cómo desarrollar, no describir cada implementación particular.

## 1.2. Persistencia de la filosofía durante el ciclo de trabajo

La filosofía del proyecto debe permanecer presente incluso cuando el contexto de trabajo de los agentes se compacte.

Se establece como comportamiento deseado que, después de una compactación de contexto, se vuelva a leer `philosophy.md` mediante el procedimiento C15.

La intención es evitar que los principios arquitectónicos y las reglas generales del proyecto se pierdan progresivamente durante sesiones de trabajo extensas.

Esta operación debe distinguirse de la carga automática del ADR.

## 1.3. Eliminar la carga automática del ADR durante las compactaciones

Se propone eliminar la carga automática del ADR en cada compactación de memoria.

La razón es que su incorporación recurrente consume un volumen considerable de contexto sin aportar necesariamente un beneficio proporcional.

El ADR debe continuar disponible como documentación de referencia, pero no necesita introducirse automáticamente en cada compactación.

La filosofía y el ADR tienen propósitos diferentes:

- `philosophy.md` contiene principios generales que deben mantenerse presentes.
- El ADR documenta decisiones arquitectónicas y sus justificaciones, y debe consultarse cuando resulte pertinente.

La eliminación de la carga automática no implica eliminar el ADR ni dejar de consultarlo cuando una tarea lo requiera.

---

# 2. iFlow: separar el hardware virtual, las máquinas y su integración

iFlow debe evolucionar hacia una arquitectura en la que la definición de sus máquinas virtuales sea completamente independiente de TextFormatter Suite.

Actualmente deben distinguirse tres conceptos:

1. Los componentes que constituyen el hardware virtual.
2. La máquina virtual que ensambla y utiliza esos componentes.
3. La integración que permite utilizar las capacidades de la máquina desde TextFormatter.

El objetivo es que cada concepto tenga su propia responsabilidad y que no se mezclen las implementaciones de hardware, ejecución e integración.

## 2.1. Separación de componentes de hardware

Cada concepto de hardware debe tener su propio bloque de implementación.

La intención es aproximarse a la metodología de diseño de hardware utilizada en HDL: definir componentes con responsabilidades delimitadas, interfaces explícitas y conexiones entre ellos.

Por ejemplo:

- Registros.
- ALU.
- Memoria.
- Buses.
- Controladores.
- Temporizadores.
- Dispositivos de entrada y salida.
- Interrupciones.
- Unidades de ejecución.

La implementación concreta dependerá de la arquitectura de cada VM, pero el principio es que cada bloque represente un componente identificable de la máquina.

Esto permite razonar sobre los componentes individualmente, probarlos de manera aislada y posteriormente ensamblarlos en una máquina funcional.

## 2.2. Diferenciación entre iFlow-16 e iFlow-32

Las dos arquitecturas deben mantener una separación explícita de sus características, capacidades y responsabilidades.

No deben tratarse simplemente como dos configuraciones de una misma máquina ni asumirse que comparten todas sus propiedades de hardware.

**iFlow-16:**

Representa la arquitectura monocore de iFlow.

Su diseño y sus componentes deben responder a las limitaciones y características propias de una máquina de un único núcleo de ejecución.

**iFlow-32:**

Representa la arquitectura multinúcleo de iFlow.

Su diseño debe contemplar las responsabilidades adicionales que implica disponer de múltiples núcleos, incluyendo la ejecución concurrente y la coordinación de los componentes que intervienen en ella.

Es importante mantener explícita esta distinción: iFlow-32 es multinúcleo, no una arquitectura de múltiples instancias de máquinas virtuales.

La separación debe reflejarse tanto en la definición de los componentes de hardware como en las responsabilidades de ejecución y coordinación.

Ambas arquitecturas deben conservar la independencia respecto a TextFormatter descrita en los apartados siguientes.

## 2.3. Separación entre hardware, VM e integración

Debe evitarse mezclar el código que define los componentes de la máquina con el código que implementa su utilización dentro de TextFormatter.

La arquitectura debe distinguir:

- **Hardware:** definición e implementación de los componentes virtuales.
- **VM:** ensamblaje, ejecución y administración de los componentes.
- **Integración:** adaptación de los servicios de la VM al entorno que los consume.

La intención es que cada concepto tenga su propio bloque arquitectónico, siguiendo una organización semejante a la que se utilizaría al diseñar hardware mediante VHDL.

## 2.4. La VM debe ser agnóstica a TextFormatter

La máquina virtual propiamente dicha debe encargarse de ensamblar los componentes de hardware, definir su funcionamiento y ejecutar los programas.

No debe conocer conceptos propios de TextFormatter, Minecraft, Bukkit, Fabric, mensajes, canales de chat ni servicios específicos de la suite.

La VM debe poder utilizarse como un proyecto independiente.

La relación deseada es:

**Hardware virtual → Máquina virtual → Adaptador de integración con TextFormatter**

El adaptador es quien traduce las capacidades de la máquina a los servicios que ofrece TxF.

Por ejemplo, si una aplicación de iFlow necesita acceder a mensajes, canales, permisos o eventos de TextFormatter, esas capacidades deben proporcionarse mediante una interfaz de integración, no incorporarse directamente al núcleo de la VM.

Esto permite desarrollar, probar y evolucionar iFlow sin arrastrar las dependencias de TextFormatter.

La independencia de la VM no significa que deba perder sus capacidades de integración, sino que estas deben pertenecer a una capa externa.

## 2.5. Separación de BIOS y ROM

Se propone separar el BIOS del ROM para evitar que ambos compartan un espacio de direccionamiento que permita comprometer la integridad de la BIOS mediante accesos indirectos a memoria.

La BIOS debe tener un espacio protegido con propiedades de ejecución directa (*Execute In Place*, XIP), mientras que el ROM debe utilizarse mediante operaciones de entrada y salida convencionales.

La intención es establecer dos responsabilidades distintas:

- **BIOS:** código privilegiado de inicialización y servicios fundamentales, protegido frente a modificaciones desde los mecanismos de acceso ordinarios de la VM.
- **ROM:** almacenamiento de contenido al que se accede mediante las operaciones correspondientes.

Esta separación pretende reducir la superficie de ataque y evitar que un direccionamiento incorrecto o una operación indirecta de memoria comprometa el código privilegiado.

La implementación debe definir explícitamente los permisos, los espacios de direccionamiento y las operaciones permitidas. XIP por sí solo no constituye una garantía de seguridad: la protección debe estar impuesta por el modelo de memoria y ejecución.

---

# 3. Sync: evolucionar hacia una infraestructura de interoperabilidad

Sync tiene potencial para convertirse en uno de los dominios más amplios de TextFormatter.

Su responsabilidad no debería limitarse a capturar eventos de chat y transmitir mensajes entre servidores. La intención es construir una infraestructura común de interoperabilidad que permita leer, escribir y sincronizar capacidades de distintas plataformas.

Esto comprende tanto las plataformas de Minecraft como las plataformas sociales.

## 3.1. Expandir las capacidades de Minecraft

Los adaptadores de Bukkit y Fabric deben ofrecer una superficie de capacidades considerablemente más amplia que la actual.

No se trata únicamente de capturar eventos de chat, conexión o desconexión.

También interesa poder interactuar con elementos y funcionalidades del entorno:

- Chat.
- Tab list.
- Scoreboards.
- MOTD.
- Nametags.
- Actionbar.
- Bossbar.
- Libros.
- Carteles.
- Otros elementos interactivos o persistentes del mundo.

La lectura y escritura deben formar parte de contratos de capacidades que los adaptadores implementan utilizando las API correspondientes de cada plataforma.

Bukkit y Fabric pueden compartir la definición de una capacidad aunque sus implementaciones internas sean diferentes.

La infraestructura común no debe depender de las API concretas de ninguna de ellas.

## 3.2. Incorporar plataformas sociales

La interoperabilidad debe extenderse más allá de Minecraft.

Entre las plataformas que interesa contemplar están:

- Discord.
- Telegram.
- Sockets y transportes externos.
- Otros proveedores de comunicación que puedan incorporarse posteriormente.

Esto supone que Sync debe poder trabajar con capacidades de plataformas que no necesariamente comparten el mismo modelo de mensajes.

Por ejemplo, Discord ofrece elementos como:

- Mensajes y canales.
- Embeds.
- Hilos.
- Reacciones.
- Edición y eliminación de mensajes.

Telegram posee sus propios mecanismos de mensajes, chats, entidades y operaciones.

No debe asumirse que todas las plataformas soportan las mismas funcionalidades. La abstracción debe representar capacidades disponibles, no fingir una equivalencia que no existe.

## 3.3. Una abstracción común de proveedores

El objetivo es que las plataformas puedan conectarse a través de una arquitectura de proveedores y adaptadores.

La infraestructura común define contratos; cada proveedor implementa las operaciones que realmente soporta.

Esto permite que TextFormatter pueda trabajar con múltiples plataformas sin incorporar dependencias específicas en el núcleo.

También debe evitarse que la selección de proveedores se convierta en una decisión automática basada exclusivamente en latencia, coste u otros factores.

La elección de proveedor debe responder a la configuración y a las decisiones de arquitectura del sistema, no a un mecanismo que seleccione automáticamente uno u otro según criterios económicos o de rendimiento.

## 3.4. Separar capacidades de transporte y capacidades de dominio

No todo debe tratarse como un simple sink de mensajes.

Es necesario distinguir entre:

- Captura de eventos.
- Lectura de información.
- Escritura y modificación de recursos.
- Publicación de mensajes.
- Sincronización.
- Transporte.
- Descubrimiento de capacidades.
- Adaptación entre modelos de plataformas.

Esta separación permitirá ampliar Sync sin convertir cada nueva funcionalidad en una extensión improvisada del sistema de chat.

La infraestructura de sincronización debe seguir siendo reutilizable y neutral, mientras que las implementaciones específicas permanecen en sus adaptadores.

## 3.5. Relación con iFlow

La expansión de Sync también aumenta las posibilidades de integración con iFlow.

Si Sync proporciona una superficie de capacidades suficientemente amplia, iFlow puede actuar como un orquestador de operaciones sobre distintas plataformas.

Por ejemplo, una misma lógica de automatización podría reaccionar a un evento de Minecraft y producir una operación en Discord, o utilizar información de una plataforma social para ejecutar una acción dentro del servidor.

Esto no significa que iFlow deba incorporar directamente las API de cada plataforma.

La VM debe mantenerse agnóstica. La integración debe realizarse a través de los servicios y adaptadores que TextFormatter proporciona al entorno de ejecución.

---

# 4. ChatTranslator: ampliar el mercado de proveedores de traducción

ChatTranslator debe dejar de depender de un conjunto limitado de backends de traducción.

La intención es ampliar considerablemente las opciones disponibles, incluyendo servicios comerciales y modelos locales.

Entre los proveedores contemplados:

- Google Cloud Translation.
- Bing Translator / Microsoft Translator.
- DeepL.
- Yandex.
- llama.cpp.

La arquitectura debe permitir incorporar estos proveedores sin acoplar el módulo principal a sus SDK o protocolos particulares.

## 4.1. Proveedores comerciales

Cada servicio debe integrarse mediante su propio backend.

La implementación debe contemplar:

- Autenticación.
- Configuración de credenciales.
- Límites de solicitudes.
- Errores y disponibilidad.
- Restricciones del proveedor.
- Normalización de respuestas.
- Manejo de formatos y placeholders.

No debe suponerse que todos los proveedores tienen idénticas capacidades o condiciones comerciales.

## 4.2. Backend LLM mediante llama.cpp

Se plantea incorporar modelos de lenguaje general como proveedor de traducción adicional mediante llama.cpp.

A diferencia de los traductores convencionales, este backend utilizaría un modelo de lenguaje instruido mediante *prompt engineering*.

La instrucción principal debe redactarse en inglés para controlar el comportamiento del modelo, independientemente del idioma de origen y destino.

El prompt debe establecer restricciones estrictas:

- Traducir el contenido sin introducir explicaciones.
- Conservar placeholders.
- Preservar etiquetas y estructuras de formato.
- No modificar identificadores ni variables.
- Respetar el idioma de destino.
- Devolver exclusivamente el resultado solicitado.

Este backend permitiría utilizar modelos locales, reduciendo la dependencia de servicios externos sin descartar los proveedores comerciales.

Debe contemplarse que un LLM general no garantiza por sí mismo la fidelidad estructural de una traducción. La validación de la salida y la preservación de los formatos deben formar parte de la integración.

---

# 5. Manager: mantener TextFormatter dentro de su nicho

Durante la evolución de la suite surgió la posibilidad de convertir TextFormatter en una plataforma mucho más general, capaz de alojar módulos completamente ajenos al mercado del texto e incluso facilitar el desarrollo de mods avanzados.

Esta dirección fue evaluada y posteriormente descartada.

**TextFormatter debe conservar su nicho: texto, comunicación, formato, traducción e interoperabilidad relacionada.**

No se pretende convertirlo en un reemplazo de Fabric, Bukkit ni de otros sistemas generales de extensibilidad.

La arquitectura interna puede ser agnóstica y reutilizable cuando corresponda, pero eso no significa que el producto deba aceptar cualquier dominio funcional.

Si en el futuro se desarrollan plataformas o suites para otros nichos, deben tener sus propias identidades y responsabilidades.

La reutilización de infraestructura no debe confundirse con la expansión indiscriminada del alcance de TextFormatter.

## 5.1. El Manager como infraestructura de distribución

El Manager debe continuar siendo responsable de administrar los paquetes que constituyen la suite.

El objetivo es que la distribución de TextFormatter se apoye en el sistema de paquetes y descubrimiento existente, evitando que el JAR del host tenga que incorporar directamente todas las funcionalidades.

## 5.2. Empaquetado del JAR final

Se propone que el JAR que se copia en `/plugins` o en el directorio correspondiente de la plataforma contenga únicamente el módulo Manager como funcionalidad principal, junto con los componentes necesarios para arrancar el entorno.

Los paquetes `apt` y `dpkg` se incluirían embebidos dentro del JAR del host.

La intención es reutilizar el mismo mecanismo de autodescubrimiento mediante metadatos `META-INF`, incluso cuando los paquetes estén dentro del propio artefacto del host.

De esta manera:

- El host proporciona el punto de entrada.
- El Manager proporciona la administración del entorno.
- `apt` y `dpkg` proporcionan las operaciones de gestión de paquetes.
- Los demás módulos se distribuyen mediante el sistema de paquetes.

No se pretende crear un mecanismo especial de carga para los componentes embebidos. El objetivo es que el autodescubrimiento existente pueda tratarlos de la misma manera que los paquetes externos.

La implementación debe respetar las reglas de instalación, registro, dependencias y ciclo de vida del Manager.

## 5.3. Empaquetado específico de cada plataforma

El arranque primario del plugin o mod debe ocurrir mediante los paquetes de tipo host correspondientes.

Esto implica:

- Embeber `host-fabric` en el JAR destinado a Fabric.
- Embeber `host-bukkit` en el JAR destinado a Bukkit.
- Embeber `host-velocity` en el JAR destinado a Velocity.
- Aplicar el mismo principio a cualquier otro host que se incorpore.

Cada artefacto debe incluir el host correspondiente a su plataforma.

Esto significa que la detección del entorno y la descarga automática del host quedan descartadas por considerarse innecesarias e inviables para el modelo de distribución deseado.

El host no debe ser un componente que el Manager tenga que descubrir y descargar para poder iniciar el entorno: debe formar parte del artefacto específico de cada plataforma.

---

# 6. Configuración y Storage: centralizar la infraestructura de persistencia

Se plantea separar la configuración YAML de su utilización directa por los diferentes módulos y convertirla en una infraestructura propia, distribuida como un paquete independiente.

Actualmente, la configuración y el almacenamiento son responsabilidades que pueden terminar dispersándose entre módulos, especialmente cuando cada uno implementa sus propias operaciones de lectura, escritura, validación y persistencia.

La intención es disponer de una API común que permita a los módulos consumir servicios de configuración y almacenamiento sin depender directamente de una implementación concreta.

## 6.1. Backend de configuración intercambiable

Se contempla que el módulo pueda soportar distintos backends:

- YAML.
- JSON.
- Potencialmente otros formatos en el futuro.

La selección del backend debe estar centralizada y no obligar a que cada módulo conozca los detalles de implementación.

El resto de la suite debe consumir una interfaz común.

Esto permitiría cambiar el formato de almacenamiento sin tener que modificar individualmente todos los módulos.

## 6.2. Directorio y responsabilidad propios

La infraestructura debe disponer de una organización propia para sus archivos y configuraciones.

Se planteó como posibilidad una estructura semejante a:

`config/storage/config.yml`

La ubicación definitiva y la organización interna deben estudiarse en función de las convenciones existentes.

Lo importante es que la configuración del propio sistema de persistencia no se confunda con las configuraciones funcionales de los módulos.

## 6.3. Inconsistencias entre YAML y JSON

Existe un problema que debe resolverse antes de adoptar varios formatos:

Dos backends podrían permitir configuraciones distintas, tener estructuras diferentes o evolucionar de forma independiente.

No se debe asumir que cambiar de YAML a JSON es una operación trivial.

Deben evaluarse explícitamente:

- Equivalencia de esquemas.
- Validación.
- Migraciones.
- Versionado.
- Valores predeterminados.
- Compatibilidad.
- Escrituras atómicas.
- Caché.
- Persistencia.
- Posible duplicación de configuraciones.

Si no se implementa migración, debe quedar definido qué significa mantener configuraciones independientes y cómo se evita que el usuario crea que ambas representan el mismo estado.

La API común debe abstraer el almacenamiento, no ocultar inconsistencias semánticas.

---

# 7. Inworld: integrar las capacidades de mundo en Sync

Inworld fue inicialmente una incógnita respecto a su responsabilidad dentro de la suite.

La aclaración posterior establece que no es simplemente un conjunto de tests: representa una implementación primitiva de las acciones de Sync sobre el mundo Minecraft.

Por tanto, su contenido debe estudiarse como parte de la evolución de `sync-bukkit` y `sync-fabric`.

La idea es que las operaciones de lectura y escritura de elementos del mundo pertenezcan a los adaptadores de plataforma correspondientes.

Por ejemplo:

- Lectura y escritura de carteles.
- Lectura y escritura de libros.
- Interacción con otros elementos persistentes del mundo.
- Capacidades específicas de Bukkit o Fabric.

Esto no implica necesariamente que todo el dominio funcional de Inworld deba desaparecer o trasladarse sin análisis.

Debe distinguirse entre:

- Capacidades de acceso a la plataforma.
- Lógica funcional propia de Inworld.
- Servicios reutilizables.
- Implementaciones que ya estén duplicadas en Sync.

La migración debe preservar las funcionalidades existentes y evitar mantener dos arquitecturas independientes para realizar operaciones equivalentes.

---

# 8. Hosts y plataformas: nomenclatura y compatibilidad

La organización de los hosts debe expresar con claridad qué plataforma representa cada implementación.

Se plantearon dos cambios de nomenclatura.

## 8.1. Renombrar Spigot a Bukkit

Se propone sustituir:

- `sync-spigot` por `sync-bukkit`.
- `spigot-host` por `bukkit-host`.

La intención es que la integración represente Bukkit y no únicamente Spigot.

Además, debe asegurarse compatibilidad estricta con CraftBukkit, no limitarse a una compatibilidad accidental derivada de Spigot.

Esto requiere verificar qué API se utilizan, qué operaciones están disponibles y cuáles necesitan adaptaciones específicas.

## 8.2. Convención de nombres para hosts

Se propone normalizar los nombres:

- `bukkit-host` → `host-bukkit`.
- `fabric-host` → `host-fabric`.
- `velocity-host` → `host-velocity`.

La finalidad es mantener una convención uniforme para los componentes que representan hosts de plataforma.

La decisión debe evaluarse considerando las dependencias, referencias, artefactos publicados, documentación y reglas de arquitectura existentes.

## 8.3. Renombramiento de PluginLogger

Se propone renombrar `PluginLogger` a `SuiteLogger` o, alternativamente, `Logger`.

La intención es que el nombre represente correctamente su responsabilidad dentro de TextFormatter Suite, en lugar de limitar su significado a un plugin.

Debe evaluarse cuál de las dos alternativas expresa mejor su alcance y evita conflictos de nomenclatura con otras implementaciones o abstracciones de logging.

El cambio debe contemplar las referencias, contratos, dependencias y posibles consumidores del componente.

---

# 9. Organización del repositorio

Se plantea reorganizar el directorio `/src` en categorías que expresen las responsabilidades principales del sistema.

Como referencia conceptual:

```text
src/
├── host/
│   ├── bukkit/
│   ├── fabric/
│   └── velocity/
│
├── sync/
│   ├── discord/
│   ├── telegram/
│   ├── socket/
│   └── ...
│
├── core/
│   └── ...
│
├── packages/
│   └── ...
│
└── ...
```

La intención es imponer esta estructura literalmente y conseguir que la organización física del repositorio refleje mejor sus dominios arquitectónicos.

Los hosts, los módulos de funcionalidad, las bibliotecas compartidas y los paquetes deben poder identificarse sin confundir sus responsabilidades.

Antes de reorganizar, deben estudiarse:

- La estructura real de Gradle.
- Las rutas de publicación.
- Los metadatos de paquetes.
- Los mecanismos de descubrimiento.
- Las reglas de arquitectura.
- Los scripts de construcción.
- Las referencias documentales.
- Las dependencias entre módulos.

Una reorganización de directorios no debe introducir acoplamiento ni alterar accidentalmente el comportamiento de la suite.

---

# 10. Web Editor: independencia arquitectónica y distribución modular

Web Editor debe conservar su identidad como módulo independiente dentro de TextFormatter Suite.

No debe confundirse su independencia funcional con una dependencia arquitectónica del Manager.

La intención es que Web Editor pueda evolucionar, distribuirse e integrarse sin que su existencia esté condicionada por la implementación particular del sistema de administración de paquetes.

## 10.1. Independencia respecto a Manager

Web Editor no debe convertirse en una funcionalidad exclusiva del Manager ni implementarse como una extensión que dependa directamente de sus mecanismos internos.

Debe tener sus propias responsabilidades, contratos y ciclo de vida.

La infraestructura común de TextFormatter puede proporcionarle servicios cuando corresponda, pero la lógica propia del editor debe permanecer independiente.

Esto permite:

- Desarrollar Web Editor sin modificar Manager.
- Mantener su arquitectura separada.
- Definir sus propias interfaces de integración.
- Evolucionar su funcionalidad sin acoplarla al sistema de paquetes.
- Reutilizar sus capacidades desde otros componentes que necesiten consumirlas.

La distribución mediante Manager, si corresponde, no debe confundirse con una dependencia de implementación respecto a Manager.

## 10.2. Relación con el editor in-game

Web Editor y el editor in-game deben poder compartir conceptos, estructuras y lógica cuando sea apropiado.

Sin embargo, no deben considerarse necesariamente la misma interfaz ni depender uno del otro.

El editor in-game constituye una representación e interfaz de interacción dentro de Minecraft, mientras que Web Editor mantiene su propia superficie de edición.

La relación entre ambos debe establecerse mediante contratos y servicios compartidos, no mediante una dependencia rígida de sus interfaces.

---

# 11. Consolidación global: auditoría de completitud y preparación para producción

La suite necesita una evaluación global mucho más profunda que una simple revisión de compilación o de errores conocidos.

Se plantea realizar una investigación exhaustiva de todo el repositorio, utilizando `AUDITORIA.md` como inventario global de ocurrencias y elementos que deben investigarse.

El objetivo es determinar el grado real de completitud de cada módulo y de la suite en su conjunto.

## 11.1. Qué debe evaluarse

La auditoría debe analizar, entre otros aspectos:

**Integridad funcional**

- Funcionalidades implementadas frente a las esperadas.
- Operaciones incompletas.
- Stubs y no-ops.
- Casos límite no cubiertos.
- Comportamientos incorrectos.
- Funciones anunciadas que realmente no existen.

**Integridad arquitectónica**

- Responsabilidades duplicadas.
- Abstracciones incompletas.
- Contratos incompatibles.
- Acoplamiento innecesario.
- Dependencias incorrectas.
- Arquitecturas paralelas que deberían estar integradas.

**Integración**

- Comunicación entre módulos.
- Compatibilidad entre plataformas.
- Integración con Manager.
- Ciclos de vida.
- Instalación, actualización y desinstalación.
- Persistencia y configuración.

**Estabilidad y rendimiento**

- Concurrencia.
- Gestión de memoria.
- Cargas elevadas.
- Errores de transporte.
- Recuperación ante fallos.
- Escalabilidad.
- Comportamiento prolongado.

**UI y UX**

- Interfaces existentes.
- Funcionalidades accesibles.
- Experiencia de configuración.
- Facilidad de administración.
- Claridad de errores.
- Coherencia entre interfaces.

## 11.2. Evaluación de completitud

Cada módulo debe recibir una evaluación razonada de su preparación para producción.

Se propone utilizar porcentajes, pero no como una puntuación arbitraria.

Por ejemplo, un módulo podría estar funcionalmente completo y, aun así, no estar preparado para producción a gran escala debido a problemas de concurrencia, estabilidad, administración o integración.

La evaluación debe explicar:

- Qué está completo.
- Qué falta.
- Qué está implementado parcialmente.
- Qué defectos comprometen su funcionamiento.
- Qué riesgos impiden su despliegue.
- Qué pruebas respaldan la evaluación.

También debe distinguirse entre preparación para producción convencional y preparación para cargas de gran escala, como las que podría experimentar un servidor de Minecraft de dimensiones similares a Hypixel.

No debe declararse un porcentaje de preparación basado únicamente en la cantidad de funcionalidades implementadas.

Los resultados de estas evaluaciones deben escribirse progresivamente en `AUDITORIA.md`, acumulando el historial hasta completar la auditoría de todos los módulos.

## 11.3. Skill `@consolidar`

Se propone investigar la creación de una skill especializada que automatice y sistematice este proceso.

La skill debería:

1. Inicializar la auditoría y reiniciar el inventario anterior cuando corresponda.
2. Recorrer los módulos y sus responsabilidades.
3. Contrastar implementaciones con contratos y documentación.
4. Identificar incoherencias, stubs, no-ops y duplicaciones.
5. Analizar la integración con otros módulos.
6. Evaluar estabilidad, UI, UX y rendimiento.
7. Estimar la completitud con justificaciones para cada módulo.
8. Producir un informe verificable.
9. Inspeccionar el inventario global de auditoría.
10. Identificar dependencias y prioridades de consolidación.

La automatización no sustituye al razonamiento técnico: debe servir para hacer repetible una auditoría que, de otro modo, sería extremadamente lenta y difícil de mantener.

El resultado debe distinguir hallazgos demostrados, inferencias y aspectos no verificados.

---

# 12. Editores gráficos dentro de Minecraft

Se plantea explorar una forma de integrar interfaces gráficas avanzadas directamente dentro del cliente de Minecraft utilizando mecanismos de representación e interacción disponibles en el juego.

La intención es que el usuario pueda acceder a herramientas de edición sin abandonar Minecraft.

No se trata simplemente de utilizar una interfaz convencional de inventario, sino de investigar las posibilidades de construir interfaces complejas mediante mecanismos avanzados del cliente, especialmente los introducidos o disponibles en Minecraft 1.21.

Esta propuesta contempla tanto la representación gráfica como los mecanismos de interacción y control de la interfaz.

## 12.1. Mecanismos avanzados de Minecraft 1.21

Se deben investigar las capacidades de Minecraft 1.21 para construir interfaces más elaboradas que las ofrecidas por los menús convencionales.

Entre los mecanismos y recursos que interesa estudiar se encuentran:

- Resource packs.
- Fuentes personalizadas.
- Glifos.
- Texturas.
- Elementos visuales personalizados.
- Shaders cuando corresponda.
- Sistemas avanzados de menús.
- Mecanismos de interacción disponibles en el cliente.
- Posibilidades de representación de interfaces no convencionales.

La investigación no debe limitarse a determinar si es posible dibujar elementos visuales, sino también cómo conseguir que estos elementos sean interactivos y puedan representar herramientas de edición reales.

## 12.2. Resource packs como sistema de interfaz

Los resource packs pueden utilizarse como parte del sistema de representación visual.

La intención es investigar cómo aprovechar sus recursos para construir interfaces gráficas personalizadas que permitan representar:

- Paneles.
- Controles.
- Elementos de navegación.
- Propiedades.
- Estructuras.
- Elementos visuales dinámicos.
- Representaciones de datos.

El cliente debe recibir los recursos necesarios para representar la interfaz, mientras que la lógica funcional permanece en el sistema correspondiente.

## 12.3. Editor in-game mediante mecanismos avanzados

Se plantea desarrollar un editor gráfico que funcione directamente dentro de Minecraft, aprovechando los mecanismos avanzados de interfaz disponibles en la versión 1.21.

El objetivo es disponer de una experiencia de edición integrada en el juego, no simplemente abrir un menú con algunas opciones.

La interfaz debe permitir representar estructuras complejas, navegar entre elementos, modificar propiedades y ejecutar operaciones de edición.

Debe investigarse qué mecanismos permiten conseguir una experiencia suficientemente completa y cuáles son sus limitaciones.

No debe asumirse que una interfaz visualmente avanzada equivale a un editor funcional: también deben resolverse la interacción, el estado, la navegación y la comunicación con la lógica del editor.

## 12.4. Movimiento de cámara traducido desde el servidor

Una de las ideas específicas de esta propuesta es utilizar el movimiento de cámara controlado desde el servidor como parte de la experiencia del editor.

La intención es que el servidor pueda traducir o coordinar las operaciones de cámara necesarias para que el cliente represente correctamente las distintas vistas y estados de la interfaz.

Esto abre la posibilidad de construir experiencias de navegación y edición que vayan más allá de los menús tradicionales.

Se debe investigar:

- Cómo controlar el movimiento de cámara desde el servidor.
- Qué mecanismos de Minecraft permiten modificar la orientación o perspectiva del cliente.
- Cómo traducir las acciones de navegación del editor en operaciones de cámara.
- Cómo sincronizar el estado de la interfaz con el estado visual del cliente.
- Qué limitaciones impone el protocolo de Minecraft.
- Cómo recuperar el control y la perspectiva originales del jugador.
- Cómo evitar que la navegación del editor interfiera con la experiencia normal de juego.

La cámara no debe considerarse únicamente un elemento decorativo: forma parte de los mecanismos potenciales de interacción y representación del editor.

La viabilidad de esta idea debe investigarse antes de definir una implementación concreta.

## 12.5. Web Editor representado dentro de Minecraft

Una de las posibilidades es representar la experiencia de Web Editor dentro de una interfaz de Minecraft.

El objetivo sería que el usuario pueda editar estructuras, configuraciones o elementos visuales directamente desde el juego.

La lógica del editor permanecería en el sistema correspondiente, mientras que Minecraft actuaría como interfaz de interacción.

Esto requiere traducir entre:

- Estado del editor.
- Representación gráfica.
- Acciones del usuario.
- Eventos de interfaz.
- Actualizaciones de estado.

Se debe investigar cómo representar nodos, conexiones, propiedades y otras estructuras de edición utilizando los recursos de interfaz del cliente.

La comunicación entre cliente y servidor debe permitir que las acciones del usuario se traduzcan en operaciones reales sobre el editor.

No debe confundirse esta propuesta con incrustar un navegador web convencional dentro de Minecraft. Se busca construir una representación nativa del editor mediante los mecanismos de interfaz del juego.

Como referencia conceptual, debe estudiarse el plugin **Ultimate UI**.

## 12.6. Relación entre el editor in-game y Web Editor

El editor in-game debe considerarse una interfaz adicional de edición, no una sustitución obligatoria de Web Editor.

Ambos pueden compartir lógica, contratos y modelos de datos, pero deben conservar su independencia arquitectónica.

Web Editor no debe depender de Manager para funcionar, y el editor in-game tampoco debe convertirse en una extensión rígida de Manager.

La relación debe establecerse mediante las interfaces y servicios correspondientes.

## 12.7. Orden de desarrollo

Esta línea de trabajo depende de que los motores, contratos y esquemas que vaya a utilizar estén suficientemente consolidados.

No tiene sentido construir una interfaz avanzada sobre una infraestructura que todavía está cambiando constantemente.

La investigación tecnológica puede realizarse con anterioridad, pero la integración funcional debe respetar la prioridad de consolidación establecida en la filosofía del proyecto.

---

# 13. Relaciones entre los dominios

Las ideas anteriores no son iniciativas independientes. Existen relaciones arquitectónicas que explican por qué deben desarrollarse de forma coordinada.

## 13.1. iFlow y Sync

iFlow necesita servicios de integración para interactuar con el entorno de TextFormatter.

Sync proporciona una superficie de capacidades sobre plataformas externas y Minecraft.

La VM no debe conocer Sync directamente, pero la integración de iFlow con TxF puede utilizar sus servicios para orquestar operaciones.

La separación de responsabilidades permite que ambos evolucionen independientemente.

## 13.2. Sync e Inworld

Inworld representa una implementación primitiva de capacidades que corresponden al acceso al mundo Minecraft.

Su evolución debe estudiarse junto con la expansión de Sync para evitar duplicaciones y unificar las implementaciones específicas de Bukkit y Fabric.

## 13.3. Manager y distribución de módulos

El Manager proporciona la infraestructura que permite instalar, administrar y descubrir los distintos componentes.

La distribución del host, el empaquetado de los componentes fundamentales y el descubrimiento de paquetes deben funcionar como un sistema coherente.

La arquitectura modular pierde parte de su valor si la distribución final depende de mecanismos especiales o de dependencias incorporadas manualmente.

## 13.4. Configuración y toda la suite

La configuración y el almacenamiento son infraestructura transversal.

Su evolución debe permitir que los módulos utilicen contratos comunes, sin que cada uno implemente sus propios mecanismos de persistencia.

No debe confundirse esta infraestructura genérica con las configuraciones particulares de cada módulo.

## 13.5. Web Editor y el editor in-game

Ambos editores pueden compartir estructuras, contratos y servicios, pero no deben depender arquitectónicamente uno del otro.

La independencia de Web Editor respecto a Manager debe mantenerse incluso cuando se integre con el editor in-game.

Minecraft representa una superficie de interacción adicional, no el propietario de la lógica de edición.

## 13.6. Consolidación y todas las propuestas

La consolidación condiciona el orden de desarrollo de todos los demás dominios.

No tiene sentido ampliar las capacidades de Sync, construir editores avanzados o expandir proveedores de traducción si las interfaces, los contratos y los mecanismos de integración sobre los que dependen todavía presentan deficiencias estructurales.

---

# 14. Dirección general de evolución

La evolución de TextFormatter debe mantener su identidad como suite especializada en texto y comunicación, mientras mejora considerablemente la calidad y amplitud de su infraestructura.

Las propuestas pueden agruparse en cuatro grandes direcciones:

**A. Independencia y separación arquitectónica**

- iFlow independiente de TxF.
- Hardware virtual separado de la VM.
- Diferenciación arquitectónica de iFlow-16 e iFlow-32.
- BIOS separado de ROM.
- Configuración y persistencia con API común.
- Hosts y paquetes con responsabilidades claras.
- Web Editor independiente de Manager.

**B. Ampliación de capacidades dentro del nicho**

- Sync como infraestructura de interoperabilidad.
- Integración con plataformas sociales.
- Lectura y escritura avanzada en Minecraft.
- Inworld integrado en los adaptadores correspondientes.
- ChatTranslator con múltiples proveedores.
- Editor gráfico accesible desde Minecraft.
- Integración de Web Editor mediante una interfaz in-game.

**C. Consolidación y distribución**

- Manager y empaquetado coherentes.
- Auditoría global de completitud.
- Skill `@consolidar`.
- Filosofía de desarrollo más completa.
- Integridad de contratos e integración entre módulos.
- Renombramiento y normalización de componentes.
- Compatibilidad estricta con CraftBukkit.

**D. Infraestructura de desarrollo y experiencia de usuario**

- Persistencia de los principios arquitectónicos durante las compactaciones.
- Eliminación de la carga automática del ADR.
- Relectura de `philosophy.md` mediante C15.
- Investigación de mecanismos avanzados de Minecraft 1.21.
- Control de cámara desde el servidor para experiencias de edición.
- Independencia de las interfaces respecto a la infraestructura de distribución.

La intención no es convertir TextFormatter en una plataforma genérica que haga cualquier cosa.

La intención es construir una suite especializada cuya infraestructura interna sea suficientemente sólida, modular y extensible como para permitir una evolución considerable sin sacrificar coherencia.

**El objetivo final es que TextFormatter deje de ser simplemente una colección de módulos funcionales y se convierta en una suite verdaderamente integrada, con responsabilidades bien definidas, capacidades interoperables y una infraestructura confiable sobre la cual seguir desarrollando.**
