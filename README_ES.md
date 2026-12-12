<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</p>

<p align="center">Asistente de IA de código abierto para Android, con datos locales por defecto</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <b>Español</b> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="assets/readme/badges/release-v2.8.0.png" width="83" height="20" alt="Versión v2.8.0"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="Descargas de archivos adjuntos a las versiones de GitHub"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="assets/readme/badges/stars-2026-12-13-116.png" width="59" height="20" alt="116 estrellas en GitHub"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="Licencia GPLv3"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 o posterior">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="art/support/qq-group.jpg"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="Código QR del grupo de QQ 905451314"></a>
  <a href="https://museai.ltd"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Sitio web de Mulin"></a>
  <a href="https://museai.ltd/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="Descargar APK desde la web oficial"></a>
</p>

<p align="center">
  <a href="#qué-es-mulin">Qué es Mulin</a> ·
  <a href="#funciones-en-detalle">Funciones en detalle</a> ·
  <a href="#descarga-e-instalación">Descarga e instalación</a> ·
  <a href="#inicio-rápido">Inicio rápido</a> ·
  <a href="#datos-y-conexiones">Datos y conexiones</a> ·
  <a href="#capturas">Capturas</a> ·
  <a href="#compilar-desde-el-código">Compilar desde el código</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## Qué es Mulin

Usa los modelos que prefieras en Android para charlar con varios asistentes, consultar tus documentos o programar tareas en el teléfono. Mulin no requiere una cuenta en la aplicación y guarda los chats, la memoria y las bases de conocimiento en el dispositivo de forma predeterminada.

## Funciones en detalle

### Conversa con un asistente o con varios

Elige un modelo y un rol para cada asistente y conversa por separado o en grupo. Mantén pulsado un mensaje para seleccionar texto o tócalo dos veces para ver sus acciones. También puedes configurar el envío de imágenes, archivos y mensajes de voz.

En un grupo, prueba «Que un asistente escriba cómo doblar un barco de papel y otro convierta los pasos en un cartel para una exposición infantil».

<details>
<summary>Lectura, tarjetas interactivas y contenido multimedia</summary>

- Lee las respuestas largas a pantalla completa. El chat admite resaltado de código, KaTeX, Mermaid y espaciado entre distintas escrituras. Si cambias de versión de una respuesta, el siguiente mensaje continúa desde la versión elegida.
- Las tarjetas HTML y SVG guardan el progreso y pueden consultar al asistente en segundo plano. Sirven para repasar vocabulario, hacer cuestionarios o construir pequeñas herramientas.
- Usa modelos distintos para conversar, crear títulos, resumir chats o mantener la memoria. Configura el reconocimiento de imágenes, el dictado o la lectura en voz alta. Puedes trabajar con PDF, DOCX, EPUB y OCR sin conexión.

</details>

<details>
<summary>Equipos de asistentes y canales de mensajería</summary>

- Da a cada asistente su propio modelo, rol, memoria y herramientas. Menciona a otro asistente con `@` o reparte tareas y comparte documentos en grupo.
- Conecta WeChat, QQ, Feishu, Telegram o DingTalk. Los canales se configuran por asistente y cada contacto conserva su propio historial.

</details>

### Encuentra respuestas en tus documentos

Importa documentos a una base de conocimiento, búscalos desde el chat y abre las fuentes que cite la respuesta. Las bases nuevas permiten buscar por palabras clave sin conexión de forma predeterminada. Activa la memoria a largo plazo si quieres que el asistente recuerde información de uso habitual.

Tras importar una guía del evento, pregunta «¿Qué tengo que preparar con antelación? Haz una lista y cita las partes relevantes del PDF».

<details>
<summary>Memoria a largo plazo y búsqueda en documentos</summary>

- El asistente puede extraer datos, resumir conversaciones y organizar sus recuerdos. Abre un recuerdo para ver el mensaje de origen y su historial de cambios.
- El perfil Sobre ti se guarda por separado en el teléfono y tiene su propio ajuste.
- Las bases nuevas buscan palabras clave sin conexión de forma predeterminada. Puedes configurar la búsqueda semántica combinada, limitar una consulta con `@documento` y abrir las fuentes citadas en las respuestas.

</details>

### Programa recordatorios y tareas en el teléfono

Asigna recordatorios o tareas programadas a un asistente y vuelve a la conversación original desde la bandeja de entrada. Añade búsqueda web, herramientas MCP, habilidades o complementos cuando los necesites. Con tu permiso, el asistente también puede manejar el teléfono.

Prueba «Recuérdame revisar los materiales del evento el viernes a las cinco de la tarde». En las tareas programadas puedes consultar la próxima ejecución y el historial.

<details>
<summary>Recordatorios, extensiones y entornos locales</summary>

- Programa recordatorios o mensajes proactivos y configura periodos de silencio.
- Gestiona MCP, habilidades y complementos desde Herramientas y complementos. Importa archivos `.skill.json`, graba pasos como habilidades reutilizables y concede los permisos de cada extensión.
- Configura accesibilidad, Shizuku, Root o Termux según lo necesites. Usa Node.js y Python en un entorno opcional de Ubuntu o ejecuta tareas de pantalla en una pantalla virtual.
- Descarga un modelo de texto o recursos de voz en el centro de recursos locales para probar el modelo sin conexión o transcribir una grabación en el teléfono.
- Conecta por SSH tu propio nodo de cómputo Linux. Las acciones en el teléfono o en remoto requieren los permisos correspondientes y pueden pedir confirmación.

</details>

### Conserva tus conversaciones y haz copias

Mulin no requiere una cuenta en la aplicación. Los chats, la memoria y las bases de conocimiento se guardan en el teléfono de forma predeterminada. Puedes cambiar el diseño de la pantalla de inicio y la apariencia o hacer una copia de tus datos y trasladarlos a otro dispositivo.

Al cambiar de teléfono, exporta una copia cifrada. En el nuevo dispositivo, revisa los chats antes de restaurarlos.

<details>
<summary>Inicio, copias y migración</summary>

- Alterna entre la pantalla de inicio con pestañas y el menú lateral. Ajusta el tema, las burbujas y el color dinámico.
- Exporta una copia local cifrada, configura copias en la nube con WebDAV o S3 o importa historiales compatibles.
- Las claves de API se protegen con Android Keystore. Puedes activar el enmascaramiento de información sensible antes del envío. En Datos y conexiones se explica qué se envía.

</details>

## Descarga e instalación

La última versión pública es **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)** y requiere **Android 8.0 (API 26) o posterior**.

| Dispositivo | APK |
| --- | --- |
| La mayoría de teléfonos Android | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| Dispositivos ARM antiguos de 32 bits | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| Arquitectura desconocida o emulador x86/x86_64 | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk) (archivo más grande) |

- [Versiones en GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de descarga](https://museai.ltd/download/)

[Ver las versiones en GitHub](https://github.com/Zer0Qing/Mulin/releases) · La insignia muestra el total de descargas de todos los archivos adjuntos a las versiones públicas de GitHub.

Usa cualquiera de estas fuentes oficiales. Para actualizar, instala un APK con la misma firma sobre la versión instalada. Haz primero una copia de tus datos locales.

## Inicio rápido

1. **Conecta un modelo.** Sigue la configuración inicial o abre más tarde los ajustes de proveedores de modelos. Prueba la opción gratuita de la aplicación o añade DeepSeek, Qwen, OpenAI, Anthropic, Gemini o una API compatible. Si el proveedor exige una clave API, introdúcela, prueba la conexión y carga la lista de modelos.
2. **Envía tu primer mensaje.** Elige un modelo de chat y empieza una conversación.

## Datos y conexiones

Las solicitudes de los modelos van directamente al proveedor que elijas. Pueden incluir mensajes, fragmentos de documentos y archivos adjuntos relevantes. El proveedor fija las cuotas y tarifas. Si alojas tu propio servicio, asegúrate de que el teléfono pueda acceder a él.

La búsqueda web, las copias en la nube y los canales de mensajería son opcionales. Los servicios configurados procesan los datos que reciben. El control del dispositivo y los scripts requieren los permisos o el entorno correspondientes.

## Capturas

Capturas en un emulador con datos de ejemplo. Abre el pie de cada captura para verla a tamaño completo en la web oficial.

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/home.webp" width="176" alt="Inicio de conversaciones"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">Inicio de conversaciones</a></td>
    <td align="center"><img src="screenshots/en/chat.webp" width="176" alt="Chat con un asistente"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat con un asistente</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/group-chat.webp" width="176" alt="Chat grupal con asistentes"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Chat grupal con asistentes</a></td>
    <td align="center"><img src="screenshots/en/knowledge.webp" width="176" alt="Base de conocimiento"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Base de conocimiento</a></td>
  </tr>
</table>

<details>
<summary>Ver más capturas</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/assistants.webp" width="176" alt="Gestión de asistentes"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Gestión de asistentes</a></td>
    <td align="center"><img src="screenshots/en/resources.webp" width="176" alt="Recursos y herramientas"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">Recursos y herramientas</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/automation.webp" width="176" alt="Automatización"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automatización</a></td>
    <td align="center"><img src="screenshots/en/settings.webp" width="176" alt="Ajustes"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">Ajustes</a></td>
  </tr>
</table>

</details>

## Stack y módulos

| Área | Tecnología |
|---|---|
| Lenguaje y UI | Kotlin 2.4 · Jetpack Compose · Material 3 |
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

Requisitos: **JDK 21** y **Android SDK** (Platform 36, Build-Tools 36.0.0).

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

Para compilación Release hace falta versión explícita y `keystore.properties` en la raíz:

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contribuir

Se aceptan Issues, PRs, plugins y traducciones:

- [Guía de contribución](CONTRIBUTING.md) · [Seguridad](SECURITY.md) · [Documentación de plugins](docs/plugin/)

---

## Apoyo y contacto

Mulin es un proyecto independiente, gratuito y de código abierto. Si te resulta útil, se agradece cualquier apoyo voluntario:

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="Grupo de WeChat">
  <img src="art/support/qq-group.jpg" width="180" alt="Grupo de QQ">
</p>

<p align="center">
  <a href="https://museai.ltd">Sitio web</a> · <a href="art/support/qq-group.jpg">Código QR del grupo de QQ</a>
</p>

Mantenido por un desarrollador independiente en Chengdu. WeChat: `QingTian07707`.

---

## Licencia

Bajo **GNU General Public License v3** (GPL v3). Consulta [LICENSE](LICENSE) y [NOTICE](NOTICE).
