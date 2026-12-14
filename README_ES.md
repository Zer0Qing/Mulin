<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin, asistente de IA para Android con datos locales por defecto">
</p>

<p align="center">Asistente de IA de código abierto para Android, con datos locales por defecto</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <b>Español</b> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="Última versión pública"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="Descargas de archivos adjuntos a las versiones de GitHub"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="Estrellas en GitHub"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="Licencia GPLv3"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 o posterior">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="Unirse al grupo de QQ 905451314"></a>
  <a href="https://getmulin.com"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Sitio web de Mulin getmulin.com"></a>
  <a href="https://getmulin.com/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="Descargar APK desde la web oficial"></a>
</p>

<p align="center">
  <a href="#qué-es-mulin">Qué es Mulin</a> ·
  <a href="#funciones-en-detalle">Funciones en detalle</a> ·
  <a href="#capturas">Capturas</a> ·
  <a href="#descarga-e-instalación">Descarga e instalación</a> ·
  <a href="#inicio-rápido">Inicio rápido</a> ·
  <a href="#compilar-desde-el-código">Compilar desde el código</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## Qué es Mulin

Mulin es un asistente de IA para Android que guarda tus datos en el dispositivo por defecto. Puedes conversar con un asistente o reunir a varios para revisar documentos, debatir una pregunta o dar seguimiento a una tarea.

Mulin no requiere una cuenta. Las conversaciones, la memoria y las bases de conocimiento se guardan en el dispositivo por defecto. Conecta el proveedor de modelos que prefieras o descarga un modelo sin conexión compatible desde el centro de recursos.

- **Retoma una conversación.** Consulta qué recuerda el asistente, abre el mensaje original y corrige o elimina el recuerdo.
- **Revisa documentos.** Importa archivos a una base de conocimiento para pedir respuestas con fuentes o encarga a varios asistentes que los comprueben en un grupo.
- **Delega una tarea.** Los recordatorios programados dejan un registro. Desde la bandeja de entrada puedes volver a la tarea o conversación de origen.
- **Conserva el resultado en la conversación.** Las respuestas admiten fórmulas, diagramas y tarjetas interactivas. Prueba a convertir un manual de un evento en una lista con fuentes y una tarjeta de repaso que recuerde el progreso.

[Ver las versiones en GitHub](https://github.com/Zer0Qing/Mulin/releases) · La insignia muestra el total de descargas de todos los archivos adjuntos a las versiones públicas de GitHub.

---

## Funciones en detalle

- **Cuatro capas de memoria.** Hechos, hoy, actividad reciente (a principios de esta semana) y memoria a largo plazo. Cuando prepares otra exposición infantil, el asistente puede recordar cómo prefieres redactar las cartelas.
- **Base de conocimiento.** Importa el PDF de la guía de un evento, selecciónalo desde la base de conocimiento en el chat y pregunta «¿A qué hora debe llegar el equipo de voluntariado y qué tiene que llevar?». Mulin busca pasajes relevantes en el material seleccionado y los envía al modelo junto con tu pregunta. Si la respuesta incluye citas, ábrelas para comprobar la fuente.
- **Automatización.** Cada viernes, pide a un asistente con acceso a la base de conocimiento que revise la guía del evento, extraiga los materiales necesarios para la semana siguiente y prepare una lista. Consulta el resultado en el historial de ejecución.

<details>
<summary><b>Cuatro capas de memoria</b> · Cómo se guarda, se recupera y se gestiona</summary>

- **De la conversación a la memoria.** Si activas la memoria a largo plazo, Mulin puede extraer hechos, preferencias y relaciones que hayas mencionado. A medida que avanza la conversación, actualiza los resúmenes y puede agrupar la información repetida al organizar la memoria.
- **Por ejemplo, al preparar una exposición.** La memoria podría guardar estas notas en las cuatro capas.
  - **Hechos importantes.** Prefieres usar pocos tecnicismos en las cartelas para niños.
  - **Hoy.** Hoy terminaste el borrador de las cartelas.
  - **Actividad reciente (a principios de esta semana).** En los últimos días has revisado varias veces la organización del voluntariado.
  - **Memoria a largo plazo.** Te encargas habitualmente de exposiciones de ciencia para niños.
- **Qué se recupera en el chat.** Ante una nueva pregunta, Mulin busca hechos relacionados con ella. Según el espacio disponible, también puede incluir elementos fijados, recuerdos organizados y resúmenes de la conversación.
- **Revisa y corrige los recuerdos.** En la página de memoria puedes buscar hechos, añadirlos a mano o actualizar la memoria. Desde un recuerdo con fuente puedes volver al mensaje original. También puedes consultar su historial de cambios y sus relaciones. Edita, elimina, fija o desfija hechos guardados, o cambia su importancia. Un asistente autorizado puede fijar lo que le pidas expresamente que recuerde.
- **Espacios y privacidad.** Puedes cambiar de espacio desde la página de memoria. Los hechos se organizan por asistente y por el espacio de memoria seleccionado. Los perfiles personales se gestionan por separado. En los ajustes puedes activar o desactivar la memoria a largo plazo y la recuperación de conversaciones, y ajustar cuánta memoria se usa. La memoria se guarda en el dispositivo por defecto. Las solicitudes a un modelo externo pueden incluir contenido relevante.
- **Seguimiento.** El asistente puede apuntar un asunto con fecha y programar un recordatorio que respete las horas de silencio y el plazo de vigencia.

</details>

<details>
<summary><b>Base de conocimiento</b> · De la importación a la consulta de las fuentes</summary>

- **Importa e indexa tus archivos.** Puedes importar por lotes formatos compatibles como PDF, Word (DOCX), PPTX, XLSX, Markdown, texto sin formato y EPUB, y reintentar solo los que fallen. Mulin extrae el texto que puede leer, lo divide en fragmentos y crea un índice en el dispositivo. Si el formato lo permite, conserva la ubicación de páginas, párrafos o celdas. Las imágenes y los escaneos pueden requerir reconocimiento de texto. El índice abarca el contenido que se haya podido leer.
- **Busca en los materiales que elijas.** Una vez indexada la guía, abre el menú «+» del chat, entra en la base de conocimiento y selecciona la guía. Cuando aparezca la mención con `@` en el cuadro de texto, escribe tu pregunta. El asistente solo puede consultar los materiales a los que tiene acceso. Las bases nuevas permiten buscar palabras clave sin conexión de forma predeterminada, por ejemplo «acreditación». Si configuras un modelo de embeddings semánticos y activas la búsqueda híbrida, también puedes localizar pasajes con un significado similar aunque estén redactados de otra forma.
- **De la respuesta a la fuente.** Mulin envía al modelo elegido los pasajes relevantes que encuentra, junto con tu pregunta. Cuando el modelo cita expresamente un pasaje encontrado, la cita se muestra en esa respuesta. Ábrela para ver el fragmento. Si la fuente y su ubicación están disponibles, puedes ir a la página del PDF, al párrafo, a la diapositiva o a la celda de la hoja de cálculo.
- **Estudia por temas.** Vincula la guía del evento y las instrucciones de voluntariado a un tema como «Formación de voluntariado» para generar un informe breve y tarjetas de repaso con fuentes. Puedes volver a generarlos si cambian los materiales.
- **Cuándo se usa un servicio externo.** La indexación y la búsqueda por palabras clave pueden hacerse en el dispositivo. Si configuras y usas el análisis de documentos en la nube, el archivo puede enviarse al servicio de análisis. Si autorizas los embeddings en la nube, los fragmentos o consultas se envían al servicio correspondiente. Si el modelo elegido está en la nube, los extractos usados en las respuestas o los materiales de estudio también pueden incluirse en sus solicitudes.

</details>

<details>
<summary><b>Chat y lectura</b> · Inicio, ramas de respuestas, tarjetas y contenido multimedia</summary>

- **Inicio y resúmenes diarios.** Cambia entre las pestañas de conversaciones, asistentes y grupos, o usa el menú lateral para abrir el espacio de trabajo, las tareas y la bandeja de entrada. Retoma un resumen anterior con el asistente que lo creó.
- **Mensajes y ramas.** Mantén pulsado para seleccionar texto y toca dos veces para abrir acciones. Edita una pregunta anterior o cambia de respuesta para seguir por esa rama. Reordena, envía o elimina los mensajes pendientes.
- **Lectura y tarjetas.** Abre respuestas largas a pantalla completa con resaltado de código, KaTeX y Mermaid. Las tarjetas HTML o SVG guardan el progreso y permiten preguntar desde la propia tarjeta.
- **Imágenes, voz y modelos.** Haz una foto o elige un archivo desde el menú «+». Mantén pulsado para hablar, suelta para enviar o desliza hacia arriba para cancelar. Configura por separado los modelos de chat, títulos, resúmenes, memoria, imágenes y voz.
- **Espacio de trabajo y creación.** Conserva borradores de imágenes y vídeos. Exporta diagramas como Mermaid o SVG, y edita presentaciones antes de exportarlas a PPTX.

</details>

<details>
<summary><b>Automatización y control del dispositivo</b> · Tareas programadas, entorno de ejecución, pantalla virtual y tu propio equipo</summary>

En el menú lateral, abre «Tareas programadas», crea una tarea con un asistente que tenga acceso al material, indica los pasos y selecciona una frecuencia semanal.

- **Cuándo se ejecuta.** Una tarea se puede ejecutar una vez, con una frecuencia o manualmente. Asigna un asistente y revisa la próxima ejecución. Algunas rutinas admiten reglas de hora o de eventos configuradas. Los seguimientos tienen sus propios plazos y horas de silencio.
- **Qué puede hacer.** Solo usa herramientas activadas y autorizadas para esa tarea y ese punto de entrada. Configura el acceso a archivos, canales o dispositivo que corresponda. Las acciones que requieren permiso esperan confirmación. Puedes tomar el control de las pantallas virtuales compatibles.
- **Cómo comprobar o parar.** Consulta horario, ejecuciones, fallos y resultados sin confirmar. Vuelve a la tarea o conversación desde la bandeja de entrada. Pausa el horario para detener futuras ejecuciones. Comprueba en el servicio de destino las acciones que ya se enviaron.
- **Qué afecta a la ejecución.** Los ajustes de segundo plano y batería de Android, el permiso de notificaciones, la red, el modelo y el estado del dispositivo pueden afectar a la ejecución y a los avisos. Comprueba el resultado en el historial.
- **Scripts y recursos sin conexión.** Descarga el entorno Ubuntu opcional para Node.js o Python. Gestiona modelos de texto y recursos de transcripción sin conexión desde el centro de recursos.
- **Tus propios equipos.** Conecta tu equipo Linux. Los ordenadores vinculados compatibles pueden continuar tareas ACP. Los equipos A2A compatibles reciben encargos y devuelven los resultados a la conversación original.

</details>

<details>
<summary><b>Asistentes, grupos, canales y complementos</b> · Reparto de tareas, bandeja de entrada y extensiones</summary>

- **Reparte el trabajo.** Cada asistente puede tener su modelo, rol, memoria y herramientas. Delega con `@` o crea un grupo. Abre los resultados de cada miembro y reintenta solo el que elijas.
- **Canales de mensajería.** Conecta WeChat, QQ, Feishu, Telegram o DingTalk. Cada asistente gestiona sus canales y mensajes. Abre la conversación de origen desde la bandeja de entrada.
- **Amplía las herramientas.** Gestiona MCP, habilidades y complementos desde Herramientas y complementos. Revisa los permisos al instalar y convierte acciones grabadas en una habilidad cuando te sirvan.

</details>

<details>
<summary><b>Apariencia, copias y privacidad</b> · Inicio, lectura, vista previa de copias y permisos</summary>

- **Ajusta la apariencia.** Cambia entre pestañas y menú lateral, elige temas, fuentes, burbujas e iconos, o asigna accesos a la mascota de pantalla.
- **Revisa antes de restaurar.** Exporta una copia local cifrada o configura WebDAV o S3. Busca conversaciones en una copia antes de restaurarla o importa historiales compatibles.
- **Elige qué compartir.** Android Keystore protege las claves API. Puedes ocultar datos sensibles antes de enviar la petición y autorizar por separado el acceso a la ciudad y al resumen de salud.

</details>

---

## Capturas

Abre el pie de cada captura para verla a tamaño completo en la web oficial. [Abrir la web de Mulin](https://getmulin.com)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/home.jpg" width="176" alt="Inicio de conversaciones"><br><a href="https://getmulin.com/assets/screenshots/en/home.webp">Inicio de conversaciones</a></td>
    <td align="center"><img src="screenshots/readme/en/chat.jpg" width="176" alt="Chat con un asistente"><br><a href="https://getmulin.com/assets/screenshots/en/chat.webp">Chat con un asistente</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/group-chat.jpg" width="176" alt="Chat grupal con asistentes"><br><a href="https://getmulin.com/assets/screenshots/en/group-chat.webp">Chat grupal con asistentes</a></td>
    <td align="center"><img src="screenshots/readme/en/knowledge.jpg" width="176" alt="Base de conocimiento"><br><a href="https://getmulin.com/assets/screenshots/en/knowledge.webp">Base de conocimiento</a></td>
  </tr>
</table>

<details>
<summary>Ver más capturas</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/assistants.jpg" width="176" alt="Gestión de asistentes"><br><a href="https://getmulin.com/assets/screenshots/en/assistants.webp">Gestión de asistentes</a></td>
    <td align="center"><img src="screenshots/readme/en/resources.jpg" width="176" alt="Recursos y herramientas"><br><a href="https://getmulin.com/assets/screenshots/en/resources.webp">Recursos y herramientas</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/automation.jpg" width="176" alt="Automatización"><br><a href="https://getmulin.com/assets/screenshots/en/automation.webp">Automatización</a></td>
    <td align="center"><img src="screenshots/readme/en/settings.jpg" width="176" alt="Ajustes"><br><a href="https://getmulin.com/assets/screenshots/en/settings.webp">Ajustes</a></td>
  </tr>
</table>

</details>

---

## Descarga e instalación

Mulin requiere Android 8.0 (API 26) o posterior. Elige el APK de tu dispositivo en los archivos adjuntos de la última versión de GitHub o descárgalo desde la web oficial.

| Dispositivo | APK que conviene elegir | Notas |
| --- | --- | --- |
| La mayoría de móviles Android recientes | `arm64-v8a` | Para la mayoría de dispositivos ARM de 64 bits |
| Dispositivo ARM antiguo de 32 bits | `armeabi-v7a` | Solo para ARM de 32 bits |
| Arquitectura desconocida o emulador x86/x86_64 | `universal` | Incluye varias arquitecturas y ocupa más |

- [Última versión en GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de descarga](https://getmulin.com/download/)

Antes de actualizar, guarda una copia de los datos locales. Instala un APK firmado con la misma clave que la aplicación que ya tienes.

---

## Inicio rápido

1. **Conecta un modelo.** Añade un proveedor durante el primer inicio o desde los ajustes de modelos y proveedores. Introduce la clave API si hace falta, comprueba la conexión y actualiza la lista de modelos.
2. **Elige el inicio.** En los ajustes de apariencia, selecciona las pestañas o el menú lateral para localizar tus asistentes, conversaciones y grupos.
3. **Envía un mensaje.** Prueba una pregunta en un chat, crea un grupo de asistentes o importa un documento a la base de conocimiento.
4. **Activa las herramientas que necesites.** Configura permisos o descarga recursos para automatizar el dispositivo, ejecutar scripts o transcribir sin conexión.

> También puedes abrir la guía desde los ajustes de la aplicación.

---

## Datos del dispositivo y conexiones externas

| | En el dispositivo | Cuándo se usa un servicio externo |
| --- | --- | --- |
| Conversaciones, memoria y bases de conocimiento | Se guardan en el dispositivo por defecto | Al consultar al modelo elegido se pueden enviar mensajes, extractos o adjuntos pertinentes |
| Búsqueda y archivos | Las bases nuevas permiten buscar palabras clave sin conexión | Los embeddings en la nube y la búsqueda web usan los servicios configurados |
| Tareas y copias | Consulta registros de tareas y exporta copias locales | Los canales, dispositivos vinculados y copias en la nube se conectan al configurarlos |

---

## Stack y módulos

| Área | Tecnología |
|---|---|
| Lenguaje y UI | Kotlin · Jetpack Compose · Material 3 |
| Arquitectura | MVVM + flujo unidireccional · Koin |
| Datos y búsqueda | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| Red y remoto | OkHttp · Ktor · JSch (túnel SSH) |
| Runtime y parsing | Runtime Ubuntu `proot` · PDFBox · ML Kit OCR · PTY/xterm propio |
| Calidad | detekt · ktlint · Android Lint · scripts CI propios |

```text
:app                        App principal (UI, sesiones, herramientas, canales, ajustes)
:ai                         Capa de proveedores (OpenAI / Anthropic / Gemini)
:memory                     Motor de memoria (hechos, resúmenes, Dream)
:conversation-core          Estado y contratos de conversación compartidos
:material3                  Color dinámico y extensiones de tema
:miniphone                  Módulo sandbox independiente
:accessibility(+provider)   Servicio de accesibilidad en proceso separado
:virtual-display-*          Protocolo y servidor de pantalla virtual
:common                     Logs, Result y utilidades compartidas
```

---

## Compilar desde el código

Necesitas JDK 21, Android SDK Platform 36 y las versiones de NDK y CMake configuradas en el proyecto.

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

Para compilar una versión firmada, configura `keystore.properties` e indica la versión explícitamente.

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contribuir

Puedes contribuir con incidencias, complementos y traducciones. Consulta la guía de contribución y ejecuta las comprobaciones y pruebas correspondientes antes de abrir una PR.

- [Guía de contribución](CONTRIBUTING.md) · [Seguridad](SECURITY.md) · [Documentación de plugins](docs/plugin/)

---

## Apoyo y contacto

Mulin es gratuito, de código abierto y de mantenimiento independiente. Comparte tu experiencia en un grupo o en GitHub. Las aportaciones son voluntarias.

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="Grupo de WeChat">
  <a href="https://qm.qq.com/q/1E0hVqxkOs"><img src="art/support/qq-group.jpg" width="180" alt="Unirse al grupo de QQ 905451314"></a>
</p>

<p align="center">
  <a href="https://getmulin.com">Sitio web</a> · <a href="art/support/qq-group.jpg">Código QR del grupo de QQ</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">Debates en GitHub</a> · <a href="assets/readme/social-preview.png">Imagen para compartir</a>
</p>

---

## Licencia

Mulin se publica bajo la Licencia Pública General de GNU, versión 3 o posterior. [LICENSE](LICENSE) · [NOTICE](NOTICE)
