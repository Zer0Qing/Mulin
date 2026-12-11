<h1 align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</h1>
<p align="center">Assistente pessoal de IA de código aberto para Android</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <b>Português</b> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0">Mulin v2.8.0</a> · <a href="https://museai.ltd/download/">Baixar APK</a> · Android 8.0+ · <a href="LICENSE">GPLv3</a><br>
  <a href="https://museai.ltd">Site oficial</a> · <a href="https://qm.qq.com/q/905451314">Grupo de QQ 905451314</a>
</p>

<p align="center">
  <a href="#o-que-é-o-mulin">O que é o Mulin</a> ·
  <a href="#download">Download</a> ·
  <a href="#início-rápido">Início rápido</a> ·
  <a href="#como-as-conexões-funcionam">Conexões</a> ·
  <a href="#recursos">Recursos</a> ·
  <a href="#capturas">Capturas</a> ·
  <a href="#compilar-do-código">Compilar</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## O que é o Mulin

**Mulin (antes Muse)** permite usar os modelos de IA que você escolher no seu celular Android. Você pode conversar, consultar documentos ou autorizar o assistente a ajudar em tarefas no aparelho. O aplicativo dispensa cadastro e guarda conversas, memória e base de conhecimento no celular por padrão.

- **Conversa e memória.** Configure modelos e funções para cada assistente, ative a memória de longo prazo quando precisar e consulte a base de conhecimento no chat.
- **Grupos e acompanhamento.** Reúna vários assistentes em uma conversa em grupo ou agende lembretes e tarefas. Os resultados podem ser consultados na conversa de origem.
- **Ferramentas e automação.** Pesquise na web, trabalhe com arquivos autorizados e crie cartões interativos. Adicione ferramentas MCP, habilidades e plugins, ou conceda permissões de automação no aparelho.

---

## Download

A versão pública mais recente é **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**, para **Android 8.0 (API 26) ou superior**.

Mantenha uma mensagem pressionada para selecionar e copiar texto ou toque duas vezes para ver mais opções. As citações mostram as fontes que o assistente consultou e usou naquela resposta.

| Seu dispositivo | APK |
| --- | --- |
| A maioria dos celulares Android | `arm64-v8a` |
| Dispositivos ARM antigos de 32 bits | `armeabi-v7a` |
| Arquitetura desconhecida ou emulador x86/x86_64 | `universal` (arquivo maior) |

- [Versões no GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de download](https://museai.ltd/download/)

Use uma das fontes oficiais acima. Para atualizar, faça backup dos dados locais e instale o APK com a mesma assinatura sobre a versão pública instalada.

---

## Início rápido

1. **Conecte um modelo.** Siga a configuração inicial ou abra os ajustes de provedores de modelos depois. Experimente a opção gratuita do aplicativo ou adicione DeepSeek, Qwen, OpenAI, Anthropic, Gemini ou um endpoint compatível. Se o provedor exigir, informe uma chave de API, teste a conexão e carregue a lista de modelos.
2. **Envie sua primeira mensagem.** Escolha um modelo de conversa e abra um chat. Você pode mudar a tela inicial nos ajustes de aparência.
3. **Ative ferramentas conforme a necessidade.** O chat de texto não exige permissões de automação. Siga as orientações do aplicativo para automatizar ações na tela ou executar scripts.

---

## Como as conexões funcionam

- **Solicitações ao modelo.** O Mulin envia do celular as mensagens e o contexto necessário ao endpoint do modelo que você escolher. O provedor na nuvem processa as solicitações e define seus limites e preços. Se o endpoint for seu, ele precisa estar acessível pelo celular.
- **Dados locais.** Histórico, memória e base de conhecimento ficam no celular por padrão. Ao usar memória, busca na base ou anexos, o conteúdo relevante pode ser incluído na solicitação ao modelo. Busca externa, backup na nuvem e canais enviam os dados correspondentes ao serviço configurado.
- **Integrações opcionais.** O MCP conecta ferramentas externas. O serviço de conexões recebe callbacks dos canais de mensagens e gerencia conexões A2A com as credenciais necessárias. Para execução remota, você pode conectar seu próprio nó Linux por SSH.

---

## Recursos

<details>
<summary><b>Chat e leitura</b> —— dois layouts, tipografia, cartões interativos, voz e visão</summary>

- **Dois layouts de início**: 3 abas clássicas ou gaveta minimalista direto para o chat.
- **Streaming resiliente**: pausar/retomar SSE, fallback automático sem streaming em fluxos vazios e níveis de raciocínio (`OFF` a `XHIGH`).
- **Tipografia limpa e leitor**: espaçamento entre CJK, texto latino, números e código inline (preservando URLs e matemática `$...$`), destaque para 20+ idiomas, KaTeX, Mermaid e leitor de artefatos em tela cheia.
- **Cartões silenciosos**: cartões HTML/SVG consultam o assistente em segundo plano (`window.muse.ask` / `saveState`) sem encher o chat de mensagens.
- **Roteamento multimodelo e visão**: modelos distintos para chat, títulos, compressão e memória; descrição visual automática em 8 dimensões ao enviar imagens para modelos sem visão.
- **Busca, voz e arquivos**: busca web configurável, navegador por sessão, ASR em streaming, TTS local/nuvem + clonagem de voz, e leitura de PDF / DOCX / EPUB / OCR offline.

</details>

<details>
<summary><b>Memória e base de conhecimento</b> —— quatro camadas, perfil independente, RAG local</summary>

- **Memória em quatro camadas**: fluxo de conversa → extração de fatos → resumos contínuos → organização Dream (com rollback).
- **Perfil "Sobre você" isolado**: cinco domínios pessoais salvos em arquivos locais privados fora da base de conhecimento, com chave própria.
- **RAG local**: busca híbrida vetorial + palavras-chave, menções `@documento`, indexação em streaming para arquivos grandes e exclusão em lote.
- **Mensagens proativas agendadas**: lembretes exatos por minutos ou data/hora, respeitando horário de silêncio.

</details>

<details>
<summary><b>Automação e Compute Node</b> —— 180+ ferramentas, proot, tela virtual, SSH</summary>

- **Mais de 180 ferramentas** (200+ com MCP, plugins e skills), carregadas sob demanda via `find_tools`.
- **Múltiplos canais**: acessibilidade em processo separado (sobrevive a atualizações), Shizuku, Root, Termux e runtime Ubuntu `proot` sob demanda para Node/Python.
- **Tela virtual e GUI Agent**: executa tarefas em tela oculta sem tomar sua tela principal.
- **Compute Node leve via SSH**: conecte seu próprio host Linux via SSH para tarefas pesadas e controle ao vivo do navegador remoto.
- **Limites de segurança**: allowlist no `device_shell`, permissões em quatro níveis, aprovações por risco e diagnóstico de restrições de bateria.

</details>

<details>
<summary><b>Multiagente, grupos, canais e plugins</b> —— WeChat / QQ / Feishu / Telegram / DingTalk</summary>

- **Multiagente e delegação `@`**: personas, modelos e memórias isoladas por assistente, além de reuniões em grupo com rodízio, debate ou moderador.
- **Cinco plataformas**: WeChat, QQ, Feishu, Telegram e DingTalk com histórico por contato e a mesma persona local.
- **MCP, Skills e plugins JS**: servidores MCP (OAuth/SSE), `.skill.json`, gravação de passos para skills e plugins JS em sandbox.

</details>

<details>
<summary><b>Aparência, backup e privacidade</b> —— temas, importação e criptografia</summary>

- **Personalização**: 12 temas claro/escuro, 8 paletas para daltonismo, cor dinâmica (Android 12+), 179 ícones autorais ([muse-icons](https://github.com/Zer0Qing/muse-icons)) e 7 idiomas.
- **Backup e migração**: exportação local criptografada, sincronização WebDAV / S3 e importação de ChatGPT, CherryStudio, Chatbox, RikkaHub e Kelivo.
- **Privacidade por padrão**: sem conta, sem telemetria, segredos no Android Keystore e mascaramento automático de dados sensíveis antes do envio.

</details>

---

## Capturas

Capturas do emulador com dados fictícios.

<p align="center">
  <img src="screenshots/en/home.webp" width="180" alt="Tela inicial de conversas">
  <img src="screenshots/en/chat.webp" width="180" alt="Conversa com um assistente">
  <img src="screenshots/en/group-chat.webp" width="180" alt="Conversa em grupo com assistentes">
  <img src="screenshots/en/knowledge.webp" width="180" alt="Base de conhecimento">
</p>
<p align="center">Ver as imagens originais no site<br>
  <a href="https://museai.ltd/assets/screenshots/en/home.webp">Tela inicial de conversas</a> · <a href="https://museai.ltd/assets/screenshots/en/chat.webp">Conversa com um assistente</a> · <a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Conversa em grupo com assistentes</a> · <a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Base de conhecimento</a>
</p>

<details>
<summary>Ver mais capturas</summary>

<p align="center">
  <img src="screenshots/en/assistants.webp" width="180" alt="Gerenciamento de assistentes">
  <img src="screenshots/en/resources.webp" width="180" alt="Recursos e ferramentas">
  <img src="screenshots/en/automation.webp" width="180" alt="Automação">
  <img src="screenshots/en/settings.webp" width="180" alt="Configurações">
</p>
<p align="center">Ver as imagens originais no site<br>
  <a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Gerenciamento de assistentes</a> · <a href="https://museai.ltd/assets/screenshots/en/resources.webp">Recursos e ferramentas</a> · <a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automação</a> · <a href="https://museai.ltd/assets/screenshots/en/settings.webp">Configurações</a>
</p>

</details>

---

## Stack e módulos

| Área | Tecnologia |
|---|---|
| Linguagem e UI | Kotlin 2.4 · Jetpack Compose · Material 3 |
| Arquitetura | MVVM + fluxo unidirecional · Koin |
| Dados e busca | Room (SQLite) · DataStore · ONNX Runtime · HNSW + FTS |
| Rede e remoto | OkHttp · Ktor · JSch (túnel SSH) |
| Runtime e parsing | Runtime Ubuntu `proot` · PDFBox · ML Kit OCR · PTY/xterm próprio |
| Qualidade | detekt · ktlint · Android Lint · scripts CI próprios |

```text
:app                        App principal (UI, sessões, ferramentas, canais, ajustes)
:ai                         Camada de provedores (OpenAI / Anthropic / Gemini)
:memory                     Motor de memória (fatos, resumos, Dream)
:conversation-core          Estado e contratos compartilhados de conversa
:material3                  Cor dinâmica e extensões de tema
:miniphone                  Módulo sandbox independente
:accessibility(+provider)   Serviço de acessibilidade em processo separado
:virtual-display-*          Protocolo e servidor de tela virtual
:common                     Logs, Result e utilitários compartilhados
```

---

## Compilar do código

Requisitos: **JDK 21** e **Android SDK** (Platform 36, Build-Tools 36.0.0).

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

Para build Release é necessário informar versão e `keystore.properties` na raiz:

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contribuir

Issues, PRs, plugins e traduções são bem-vindos:

- [Guia de contribuição](CONTRIBUTING.md) · [Segurança](SECURITY.md) · [Documentação de plugins](docs/plugin/)

---

## Apoio e contato

O Mulin é um projeto independente, gratuito e de código aberto. Se ele te ajudar, qualquer apoio voluntário é bem-vindo:

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="Grupo no WeChat">
  <img src="art/support/qq-group.jpg" width="180" alt="Grupo no QQ">
</p>

Mantido por um desenvolvedor independente em Chengdu. WeChat: `QingTian07707`.

---

## Licença

Sob **GNU General Public License v3** (GPL v3). Veja [LICENSE](LICENSE) e [NOTICE](NOTICE).
