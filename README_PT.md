<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin">
</p>

<p align="center">Assistente de IA de código aberto para Android, com dados locais por padrão</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <b>Português</b> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="assets/readme/badges/release-v2.8.0.png" width="83" height="20" alt="Versão v2.8.0"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="Downloads de arquivos anexados às versões no GitHub"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="assets/readme/badges/stars-2026-12-13-116.png" width="59" height="20" alt="116 estrelas no GitHub"></a>
  <a href="LICENSE"><img src="assets/readme/badges/license-gplv3-v1.png" width="80" height="20" alt="Licença GPLv3"></a>
  <img src="assets/readme/badges/android-8.0-plus-v1.png" width="78" height="20" alt="Android 8.0 ou superior">
  <img src="assets/readme/badges/kotlin-2.4.0.png" width="70" height="20" alt="Kotlin 2.4.0">
</p>
<p align="center">
  <a href="art/support/qq-group.jpg"><img src="assets/readme/badges/qq-group-v1.png" width="157" height="28" alt="Código QR do grupo de QQ 905451314"></a>
  <a href="https://museai.ltd"><img src="assets/readme/badges/website-v1.png" width="153" height="28" alt="Site do Mulin"></a>
  <a href="https://museai.ltd/download/"><img src="assets/readme/badges/download-apk-v1.png" width="121" height="28" alt="Baixar APK no site oficial"></a>
</p>

<p align="center">
  <a href="#o-que-é-o-mulin">O que é o Mulin</a> ·
  <a href="#recursos-em-detalhe">Recursos em detalhe</a> ·
  <a href="#download-e-instalação">Download e instalação</a> ·
  <a href="#início-rápido">Início rápido</a> ·
  <a href="#dados-e-conexões">Dados e conexões</a> ·
  <a href="#capturas">Capturas</a> ·
  <a href="#compilar-do-código">Compilar do código</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## O que é o Mulin

Escolha seus modelos no Android para conversar com vários assistentes, consultar seus documentos ou agendar tarefas no celular. O Mulin não exige conta no aplicativo e guarda conversas, memória e bases de conhecimento no aparelho por padrão.

## Recursos em detalhe

### Converse com um assistente ou em grupo

Escolha um modelo e um papel para cada assistente e converse individualmente ou em grupo. Pressione uma mensagem para selecionar texto ou toque duas vezes para abrir as ações. Também é possível configurar o envio de imagens, arquivos e mensagens de voz.

Em um grupo, experimente “Peça a um assistente para escrever como dobrar um barco de papel e a outro para transformar as instruções em um cartaz para crianças”.

<details>
<summary>Leitura, cartões interativos e mídias</summary>

- Leia respostas longas em tela cheia. O chat tem destaques de código, KaTeX, Mermaid e ajuste de espaçamento entre sistemas de escrita. Ao trocar a versão de uma resposta, a próxima mensagem segue a versão escolhida.
- Cartões em HTML e SVG podem salvar seu progresso e consultar o assistente em segundo plano. Use-os para estudar vocabulário, responder a um quiz ou criar pequenas ferramentas.
- Use modelos diferentes para conversar, gerar títulos, resumir conversas ou organizar a memória. Configure a interpretação de imagens, a entrada por voz e a leitura em voz alta, ou trabalhe com PDF, DOCX, EPUB e OCR offline.

</details>

<details>
<summary>Equipes de assistentes e canais de mensagens</summary>

- Escolha modelo, papel, memória e ferramentas para cada assistente. Chame outro assistente com `@` no chat ou divida tarefas e compartilhe materiais em grupo.
- Conecte WeChat, QQ, Feishu, Telegram ou DingTalk. Os canais são separados por assistente e cada contato mantém seu próprio histórico.

</details>

### Encontre respostas nos seus documentos

Importe documentos para uma base de conhecimento, pesquise pelo chat e abra as fontes citadas na resposta. Novas bases já permitem pesquisar palavras-chave sem conexão. Ative a memória de longo prazo se quiser que o assistente guarde informações que você usa com frequência.

Depois de importar o guia de um evento, pergunte “O que preciso preparar com antecedência? Crie uma lista e cite os trechos do PDF”.

<details>
<summary>Memória de longo prazo e busca em documentos</summary>

- O assistente pode extrair informações, resumir conversas e organizar a memória. Abra uma memória para consultar a mensagem de origem e o histórico de alterações.
- O perfil Sobre você fica separado no aparelho e tem seu próprio controle.
- Bases novas usam busca por palavras-chave offline por padrão. Você pode configurar busca semântica combinada, limitar a consulta com `@documento` e abrir as fontes citadas na resposta.

</details>

### Agende lembretes e tarefas no celular

Atribua lembretes ou tarefas agendadas a um assistente e volte à conversa original pela caixa de entrada. Adicione busca na web, ferramentas MCP, habilidades ou plugins conforme precisar. Com sua permissão, o assistente também pode operar o celular.

Experimente “Lembre-me de conferir os materiais do evento às 17h de sexta-feira”. Veja o próximo horário e o histórico nas tarefas agendadas.

<details>
<summary>Lembretes, extensões e ambientes locais</summary>

- Agende lembretes ou mensagens proativas e defina horários de silêncio.
- Gerencie MCP, habilidades e plugins em Ferramentas e plugins. Importe `.skill.json`, grave etapas como habilidades reutilizáveis e conceda as permissões de cada extensão.
- Configure acessibilidade, Shizuku, Root ou Termux conforme precisar. Rode Node.js e Python em um ambiente Ubuntu opcional ou execute tarefas de interface em uma tela virtual.
- Baixe um modelo de texto ou recursos de voz na central local para testar um modelo offline ou transcrever uma gravação no celular.
- Conecte seu próprio nó Linux por SSH. Ações no aparelho ou no computador remoto exigem as permissões correspondentes e podem pedir confirmação.

</details>

### Guarde suas conversas e faça backups

O Mulin não exige uma conta no aplicativo. Conversas, memória e bases de conhecimento ficam no celular por padrão. Você pode mudar o layout da tela inicial e a aparência ou fazer backup dos dados e levá-los para outro dispositivo.

Antes de trocar de celular, exporte um backup criptografado. No aparelho novo, confira as conversas antes de restaurá-las.

<details>
<summary>Tela inicial, backups e migração</summary>

- Alterne entre abas e menu lateral ou personalize o tema, os balões e as cores dinâmicas.
- Exporte um backup local criptografado, configure o backup na nuvem por WebDAV ou S3 ou importe históricos compatíveis.
- As chaves de API são protegidas pelo Android Keystore. Você pode ativar a ocultação de informações sensíveis antes do envio. Em Dados e conexões, veja o que é enviado.

</details>

## Download e instalação

A versão pública mais recente é **[v2.8.0](https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0)**, para **Android 8.0 (API 26) ou superior**.

| Seu dispositivo | APK |
| --- | --- |
| A maioria dos celulares Android | [`arm64-v8a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk) |
| Dispositivos ARM antigos de 32 bits | [`armeabi-v7a`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_armeabi-v7a.apk) |
| Arquitetura desconhecida ou emulador x86/x86_64 | [`universal`](https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_universal.apk) (arquivo maior) |

- [Versões no GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de download](https://museai.ltd/download/)

[Ver versões no GitHub](https://github.com/Zer0Qing/Mulin/releases) · O selo mostra o total de downloads de todos os arquivos anexados às versões públicas no GitHub.

Use uma das fontes oficiais acima. Para atualizar, faça backup dos dados locais e instale o APK com a mesma assinatura sobre a versão pública instalada.

## Início rápido

1. **Conecte um modelo.** Siga a configuração inicial ou abra os ajustes de provedores de modelos depois. Experimente a opção gratuita do aplicativo ou adicione DeepSeek, Qwen, OpenAI, Anthropic, Gemini ou um endpoint compatível. Se o provedor exigir, informe uma chave de API, teste a conexão e carregue a lista de modelos.
2. **Envie a primeira mensagem.** Escolha um modelo de chat e inicie uma conversa.

## Dados e conexões

As solicitações aos modelos vão direto ao provedor que você escolher. Elas podem incluir mensagens, trechos de documentos e anexos relevantes. O provedor define as cotas e os preços. Se usar um servidor próprio, verifique se o celular consegue acessá-lo.

A busca na web, o backup na nuvem e os canais de mensagens são opcionais. Os serviços configurados tratam os dados que recebem. Ações no dispositivo e scripts exigem as permissões ou o ambiente de execução correspondente.

## Capturas

Capturas feitas no emulador com dados de exemplo. Abra a legenda de uma captura para vê-la em tamanho original no site oficial.

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/home.webp" width="176" alt="Tela inicial de conversas"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">Tela inicial de conversas</a></td>
    <td align="center"><img src="screenshots/en/chat.webp" width="176" alt="Conversa com um assistente"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">Conversa com um assistente</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/group-chat.webp" width="176" alt="Conversa em grupo com assistentes"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Conversa em grupo com assistentes</a></td>
    <td align="center"><img src="screenshots/en/knowledge.webp" width="176" alt="Base de conhecimento"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Base de conhecimento</a></td>
  </tr>
</table>

<details>
<summary>Ver mais capturas</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/en/assistants.webp" width="176" alt="Gerenciamento de assistentes"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Gerenciamento de assistentes</a></td>
    <td align="center"><img src="screenshots/en/resources.webp" width="176" alt="Recursos e ferramentas"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">Recursos e ferramentas</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/en/automation.webp" width="176" alt="Automação"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automação</a></td>
    <td align="center"><img src="screenshots/en/settings.webp" width="176" alt="Configurações"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">Configurações</a></td>
  </tr>
</table>

</details>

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

<p align="center">
  <a href="https://museai.ltd">Site oficial</a> · <a href="art/support/qq-group.jpg">Código QR do grupo de QQ</a>
</p>

Mantido por um desenvolvedor independente em Chengdu. WeChat: `QingTian07707`.

---

## Licença

Sob **GNU General Public License v3** (GPL v3). Veja [LICENSE](LICENSE) e [NOTICE](NOTICE).
