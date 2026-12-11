<h1 align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</h1>
<p align="center">Asistente personal de IA de código abierto para Android</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <b>Español</b> · <a href="README_PT.md">Português</a> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">Descargar APK</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">Sitio web</a> · <a href="https://qm.qq.com/q/905451314">Grupo de QQ 905451314</a>
</p>

<p align="center">
  <a href="#qué-es-mulin">Qué es Mulin</a> ·
  <a href="#descarga">Descarga</a> ·
  <a href="#inicio-rápido">Inicio rápido</a> ·
  <a href="#cómo-funcionan-las-conexiones">Conexiones</a> ·
  <a href="#funciones">Funciones</a> ·
  <a href="#capturas">Capturas</a> ·
  <a href="#compilar-desde-el-código">Compilar</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## Qué es Mulin

**Mulin (antes Muse)** te permite usar los modelos de IA que elijas en tu teléfono Android. Puedes conversar, consultar documentos o dar permiso al asistente para ayudarte con tareas del dispositivo. La aplicación no requiere una cuenta y guarda las conversaciones, la memoria y la base de conocimiento en el teléfono de forma predeterminada.

- **Chat y memoria.** Configura asistentes con sus propios modelos y roles, activa la memoria a largo plazo cuando la necesites y consulta tu base de conocimiento desde el chat.
- **Grupos y seguimiento.** Reúne a varios asistentes en un chat grupal o programa recordatorios y tareas cuyos resultados puedes consultar en la conversación de origen.
- **Herramientas y automatización.** Busca en la web, trabaja con archivos autorizados y crea tarjetas interactivas en el chat. Puedes añadir herramientas MCP, habilidades y complementos, y conceder permisos para las acciones en el dispositivo.

---

## Descarga

La última versión pública es **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)** y requiere **Android 8.0 (API 26) o posterior**.

Mantén pulsado un mensaje para seleccionar y copiar texto, o tócalo dos veces para ver más opciones. Las citas indican qué fuentes consultó y utilizó el asistente en esa respuesta.

| Dispositivo | APK |
| --- | --- |
| La mayoría de teléfonos Android | `arm64-v8a` |
| Dispositivos ARM antiguos de 32 bits | `armeabi-v7a` |
| Arquitectura desconocida o emulador x86/x86_64 | `universal` (archivo más grande) |

- [Versiones en GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de descarga](https://museai.ltd/download/)

Usa cualquiera de estas fuentes oficiales. Para actualizar, instala un APK con la misma firma sobre la versión instalada. Haz primero una copia de tus datos locales.

---

## Inicio rápido

1. **Conecta un modelo.** Sigue la configuración inicial o abre más tarde los ajustes de proveedores de modelos. Prueba la opción gratuita de la aplicación o añade DeepSeek, Qwen, OpenAI, Anthropic, Gemini o una API compatible. Si el proveedor exige una clave API, introdúcela, prueba la conexión y carga la lista de modelos.
2. **Envía tu primer mensaje.** Elige un modelo de chat y abre una conversación. Puedes cambiar el diseño de inicio en los ajustes de apariencia.
3. **Activa las herramientas que necesites.** El chat de texto no requiere permisos de automatización. Sigue las indicaciones de la aplicación para automatizar acciones en pantalla o ejecutar scripts.

---

## Cómo funcionan las conexiones

- **Solicitudes al modelo.** Mulin envía desde el teléfono tus mensajes y el contexto necesario al endpoint del modelo elegido. Un proveedor en la nube procesa esas solicitudes y fija sus límites y tarifas. El teléfono debe poder acceder a cualquier endpoint que alojes por tu cuenta.
- **Datos locales.** El historial, la memoria y la base de conocimiento se guardan en el teléfono por defecto. Al usar memoria, búsquedas en la base de conocimiento o archivos adjuntos, el contenido pertinente puede incluirse en la solicitud al modelo. Las búsquedas externas, copias en la nube y canales usan los servicios que configures.
- **Integraciones opcionales.** MCP conecta herramientas externas. El servicio de conexiones gestiona los callbacks de mensajería y las conexiones A2A con las credenciales que correspondan. Puedes conectar tu propio nodo Linux por SSH para realizar tareas remotas.

---

## Funciones

<details>
<summary><b>Chat y lectura</b> —— dos inicios, tipografía, tarjetas interactivas, voz y visión</summary>

- **Dos diseños de inicio**: 3 pestañas clásicas o cajón minimalista directo al chat.
- **Streaming resistente**: pausar/reanudar SSE, respaldo automático sin streaming ante flujos vacíos y niveles de razonamiento (`OFF` a `XHIGH`).
- **Tipografía cuidada y lector**: espaciado limpio entre texto CJK, palabras latinas, números y código en línea (sin romper URLs ni fórmulas `$...$`), resaltado en más de 20 idiomas, KaTeX, Mermaid y lector de artefactos a pantalla completa.
- **Tarjetas silenciosas**: las tarjetas HTML/SVG consultan al asistente en segundo plano (`window.muse.ask` / `saveState`) sin llenar el chat de mensajes por cada clic.
- **Enrutado multimodelo y visión**: modelos separados para chat, títulos, compresión y memoria; descripción automática en 8 dimensiones al enviar imágenes a modelos sin visión.
- **Búsqueda, voz y archivos**: búsqueda web configurable, navegador por sesión, ASR en streaming, TTS local/nube + clonación de voz, y lectura de PDF / DOCX / EPUB / OCR sin conexión.

</details>

<details>
<summary><b>Memoria y base de conocimiento</b> —— cuatro capas, perfil independiente, RAG local</summary>

- **Memoria en cuatro capas**: flujo de chat → extracción de hechos → resúmenes continuos → organización Dream (con rollback).
- **Perfil "Sobre ti" independiente**: cinco ámbitos personales guardados en archivos locales privados fuera de la base de conocimiento, con interruptor propio.
- **RAG local**: búsqueda híbrida vectorial + palabras clave, menciones `@documento`, indexado en streaming para archivos grandes y borrado por lotes.
- **Mensajes proactivos programados**: recordatorios exactos por minutos o fecha/hora, respetando horas de silencio.

</details>

<details>
<summary><b>Automatización y Compute Node</b> —— 180+ herramientas, proot, pantalla virtual, SSH</summary>

- **Más de 180 herramientas** (200+ con MCP, plugins y skills), cargadas bajo demanda con `find_tools`.
- **Múltiples canales**: accesibilidad en proceso independiente (sobrevive a actualizaciones), Shizuku, Root, Termux y runtime `proot` Ubuntu bajo demanda para Node/Python.
- **Pantalla virtual y GUI Agent**: ejecuta flujos multipaso en una pantalla oculta sin bloquear tu pantalla principal.
- **Compute Node ligero por SSH**: conecta tu propia máquina Linux por SSH para tareas pesadas y control en vivo del navegador remoto.
- **Límites de seguridad**: lista blanca en `device_shell`, permisos en cuatro niveles, aprobaciones por riesgo y diagnóstico de ahorro de batería.

</details>

<details>
<summary><b>Multiasistente, grupos, canales y plugins</b> —— WeChat / QQ / Feishu / Telegram / DingTalk</summary>

- **Multiasistente y `@` delegación**: personas, modelos y memorias independientes por asistente, además de reuniones grupales con turnos, debate o moderador.
- **Cinco plataformas**: WeChat, QQ, Feishu, Telegram y DingTalk con historial separado por contacto y la misma persona local.
- **MCP, Skills y plugins JS**: servidores MCP (OAuth/SSE), `.skill.json`, grabación de pasos a skills y plugins JS en sandbox.

</details>

<details>
<summary><b>Apariencia, copias y privacidad</b> —— temas, importación y cifrado</summary>

- **Personalización**: 12 temas claro/oscuro, 8 paletas para daltonismo, color dinámico (Android 12+), 179 iconos propios ([muse-icons](https://github.com/Zer0Qing/muse-icons)) y 7 idiomas.
- **Copias e importación**: exportación local cifrada, WebDAV / S3 e importación desde ChatGPT, CherryStudio, Chatbox, RikkaHub y Kelivo.
- **Privacidad por defecto**: sin cuenta, sin analíticas, secretos en Android Keystore y enmascarado automático de datos sensibles antes de enviar.

</details>

---

## Capturas

Capturas del emulador con datos ficticios.

<p align="center">
  <img src="screenshots/en/home.webp" width="180" alt="Inicio de conversaciones">
  <img src="screenshots/en/chat.webp" width="180" alt="Chat con un asistente">
  <img src="screenshots/en/group-chat.webp" width="180" alt="Chat grupal con asistentes">
  <img src="screenshots/en/knowledge.webp" width="180" alt="Base de conocimiento">
</p>
<p align="center">Ver los originales en la web<br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">Inicio de conversaciones</a> · <a href="https://museai.ltd/assets/screenshots/en/chat.webp">Chat con un asistente</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Chat grupal con asistentes</a> · <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Base de conocimiento</a>
</p>

<details>
<summary>Ver más capturas</summary>

<p align="center">
  <img src="screenshots/en/assistants.webp" width="180" alt="Gestión de asistentes">
  <img src="screenshots/en/resources.webp" width="180" alt="Recursos y herramientas">
  <img src="screenshots/en/automation.webp" width="180" alt="Automatización">
  <img src="screenshots/en/settings.webp" width="180" alt="Ajustes">
</p>
<p align="center">Ver los originales en la web<br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Gestión de asistentes</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">Recursos y herramientas</a> · <a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automatización</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">Ajustes</a>
</p>

</details>

---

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

Mantenido por un desarrollador independiente en Chengdu. WeChat: `QingTian07707`.

---

## Licencia

Bajo **GNU General Public License v3** (GPL v3). Consulta [LICENSE](LICENSE) y [NOTICE](NOTICE).
