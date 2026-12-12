<p align="center">
  <img src="assets/readme/banner-en.png" width="100%" alt="Mulin, assistente de IA para Android com armazenamento local por padrão">
</p>

<p align="center">Assistente de IA de código aberto para Android, com dados locais por padrão</p>

<p align="center">
  <a href="README.md">中文</a> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a> · <a href="README_ES.md">Español</a> · <b>Português</b> · <a href="README_RU.md">Русский</a>
</p>

<p align="center">
  <a href="https://github.com/Zer0Qing/Mulin/releases/latest"><img src="https://img.shields.io/github/v/release/Zer0Qing/Mulin?style=flat-square&amp;label=release" alt="Versão pública mais recente"></a>
  <a href="https://github.com/Zer0Qing/Mulin/releases"><img src="https://img.shields.io/github/downloads/Zer0Qing/Mulin/total?style=flat-square" alt="Downloads de arquivos anexados às versões no GitHub"></a>
  <a href="https://github.com/Zer0Qing/Mulin"><img src="https://img.shields.io/github/stars/Zer0Qing/Mulin?style=flat-square" alt="Estrelas no GitHub"></a>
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
  <a href="#capturas">Capturas</a> ·
  <a href="#download-e-instalação">Download e instalação</a> ·
  <a href="#início-rápido">Início rápido</a> ·
  <a href="#compilar-do-código">Compilar do código</a> ·
  <a href="#contribuir">Contribuir</a>
</p>

---

## O que é o Mulin

Mulin é um assistente de IA para Android que mantém seus dados no dispositivo por padrão. Converse com um assistente ou reúna vários para analisar documentos, discutir uma questão ou acompanhar uma tarefa.

O Mulin não exige uma conta. Conversas, memória e bases de conhecimento ficam no dispositivo por padrão. Conecte o provedor de modelos que preferir ou baixe um modelo offline compatível na central de recursos.

- **Retome uma conversa.** Veja o que o assistente lembra, abra a mensagem de origem e corrija ou apague a memória.
- **Leia documentos em conjunto.** Importe arquivos para uma base de conhecimento e solicite respostas com fontes ou peça a vários assistentes que revisem o material em um grupo.
- **Delegue uma tarefa.** Lembretes agendados deixam um registro. Abra a conversa ou tarefa de origem pela caixa de entrada.
- **Mantenha os resultados na conversa.** As respostas podem trazer fórmulas, diagramas e cartões interativos. Experimente transformar o manual de um evento em uma lista com fontes e um cartão de revisão que guarda seu progresso.

[Ver versões no GitHub](https://github.com/Zer0Qing/Mulin/releases) · O selo mostra o total de downloads de todos os arquivos anexados às versões públicas no GitHub.

---

## Recursos em detalhe

- **Memória de longo prazo.** Experimente “Use palavras simples nas etiquetas para crianças”. O assistente pode recuperar essa preferência ao conversar sobre outra exposição. Abra a memória para corrigir ou desafixar.
- **Automação.** Toda sexta-feira, peça a um assistente com acesso à base de conhecimento que leia o guia do evento, extraia os materiais da próxima semana e prepare uma lista. Confira o resultado no histórico de execução.

<details>
<summary><b>Chat e leitura</b> · Tela inicial, ramificações, cartões e mídias</summary>

- **Tela inicial e boletins diários.** Alterne entre as abas de conversas, assistentes e grupos ou abra a gaveta para encontrar o espaço de trabalho, as tarefas e a caixa de entrada. Retome o assunto de um boletim com o assistente que o escreveu.
- **Mensagens e ramificações.** Pressione para selecionar texto e toque duas vezes para abrir as ações da mensagem. Edite uma pergunta anterior ou selecione uma resposta para seguir daquele ponto. Reordene, envie ou remova mensagens pendentes.
- **Leitura e cartões.** Abra respostas longas em tela cheia, com destaque de código, KaTeX e Mermaid. Cartões HTML ou SVG guardam seu progresso e permitem fazer perguntas dentro do cartão.
- **Imagens, voz e modelos.** Tire uma foto ou escolha um arquivo no menu «+». Pressione para falar, solte para enviar ou deslize para cima para cancelar. Configure modelos para chat, títulos, resumos, memória, imagens e voz.
- **Espaço de trabalho e criação.** Guarde rascunhos de imagens e vídeos, exporte fluxogramas como Mermaid ou SVG e edite apresentações antes de exportar para PPTX.

</details>

<details>
<summary><b>Memória e base de conhecimento</b> · Fontes, importação em lote, busca offline e acompanhamento</summary>

- **Como a memória se forma.** Com a memória de longo prazo ativada, o Mulin pode extrair fatos, preferências e relações das conversas. Conversas longas ganham resumos ao longo do tempo, e a organização pode reunir fatos repetidos. Você também pode adicionar um fato manualmente.
- **Guarde o que importa.** Edite, exclua, ajuste a importância ou fixe um fato salvo. Um assistente autorizado pode fixar algo que você explicitamente pedir para lembrar. Abra a memória para ver a mensagem original, as alterações e as relações.
- **Como a memória volta à conversa.** A rodada seguinte procura fatos relacionados à pergunta e pode usar itens fixados, memórias organizadas e resumos dentro do limite de contexto. A página de memória permite buscar, trocar de espaço ou atualizar manualmente.
- **Escopo e controles.** Os fatos são organizados por assistente e espaço. Perfis pessoais são separados. Nas configurações, controle a memória de longo prazo, a recuperação de conversas e o espaço de contexto usado. Por padrão, os dados ficam no dispositivo. Solicitações a modelos externos podem incluir trechos relevantes.
- **Importação e busca.** Importe arquivos em lote e tente novamente só os que falharam. Bases novas oferecem busca offline por palavras-chave. Configure um modelo de embeddings para busca híbrida e use `@documento` para limitar a consulta.
- **Citações com acesso à fonte.** A citação acompanha a resposta selecionada e pode abrir a página do PDF, o parágrafo, o slide ou a célula da planilha. Use materiais vinculados a um tema para criar boletins e cartões com fontes.
- **Acompanhamento.** O assistente pode registrar um assunto com data e agendar um lembrete que respeita o horário de silêncio e o prazo de validade.

</details>

<details>
<summary><b>Automação e controle do dispositivo</b> · Agendamentos, ambiente de execução, tela virtual e seu próprio host</summary>

Na gaveta, abra “Tarefas agendadas”, crie uma tarefa com um assistente que tem acesso ao material, informe as etapas e configure a repetição semanal.

- **Quando uma tarefa começa.** Agende para uma vez ou em intervalos, ou execute manualmente. Atribua a um assistente e veja a próxima execução. Algumas rotinas aceitam horários ou eventos configurados. Os acompanhamentos têm horários de silêncio e prazos próprios.
- **O que pode fazer.** Só são usadas ferramentas habilitadas e autorizadas para a tarefa e seu ponto de entrada. Configure o acesso aos arquivos, canais e dispositivo conforme o caso. Ações que exigem aprovação aguardam confirmação. Você pode assumir o controle de uma tela virtual compatível.
- **Como verificar ou parar.** Veja horários, execuções, falhas e resultados não confirmados. Volte à tarefa ou conversa pela caixa de entrada. Pause o agendamento para suspender execuções futuras. Confira no serviço de destino as ações já enviadas.
- **O que afeta a execução.** Configurações de segundo plano e bateria do Android, permissão de notificações, rede, modelos e prontidão do dispositivo podem afetar a execução ou a entrega. Consulte o histórico para ver o resultado.
- **Scripts e recursos offline.** Baixe o ambiente Ubuntu opcional para Node.js ou Python. Gerencie na central de recursos os modelos de texto offline e os recursos de transcrição.
- **Seus próprios dispositivos.** Conecte um host Linux seu. Computadores pareados que oferecem suporte podem continuar tarefas ACP. Dispositivos A2A compatíveis podem receber tarefas e devolver resultados à conversa de origem.

</details>

<details>
<summary><b>Assistentes, grupos, canais e plugins</b> · Divisão de tarefas, caixa de entrada e extensões</summary>

- **Divida o trabalho.** Cada assistente pode ter seu próprio modelo, papel, memória e ferramentas. Delegue com `@` ou reúna assistentes em um grupo. Veja os resultados individuais e repita a tarefa só para quem precisar.
- **Canais de mensagens.** Conecte WeChat, QQ, Feishu, Telegram ou DingTalk. Cada assistente gerencia seus canais e mensagens. Abra a conversa de origem pela caixa de entrada.
- **Ferramentas e extensões.** Gerencie MCP, habilidades e plugins em Ferramentas e plugins. Revise as permissões na instalação. Você também pode transformar ações gravadas no celular em uma habilidade.

</details>

<details>
<summary><b>Aparência, backup e privacidade</b> · Tela inicial, leitura, revisão de backups e permissões</summary>

- **Ajuste a aparência.** Alterne entre abas e gaveta, escolha temas, fontes, balões e ícones ou configure atalhos no mascote da tela.
- **Revise antes de restaurar.** Exporte um backup local criptografado ou configure WebDAV ou S3. Procure conversas em um backup antes de restaurar ou importe históricos compatíveis.
- **Escolha o que compartilhar.** O Android Keystore protege chaves de API. Ative o mascaramento de dados sensíveis antes de enviar solicitações e autorize separadamente o acesso à cidade e ao resumo de saúde.

</details>

---

## Capturas

Capturas feitas no emulador com dados de exemplo. Abra a legenda de uma captura para vê-la em tamanho original no site oficial. [Abrir o site do Mulin](https://museai.ltd)

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/home.jpg" width="176" alt="Tela inicial de conversas"><br><a href="https://museai.ltd/assets/screenshots/en/home.webp">Tela inicial de conversas</a></td>
    <td align="center"><img src="screenshots/readme/en/chat.jpg" width="176" alt="Conversa com um assistente"><br><a href="https://museai.ltd/assets/screenshots/en/chat.webp">Conversa com um assistente</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/group-chat.jpg" width="176" alt="Conversa em grupo com assistentes"><br><a href="https://museai.ltd/assets/screenshots/en/group-chat.webp">Conversa em grupo com assistentes</a></td>
    <td align="center"><img src="screenshots/readme/en/knowledge.jpg" width="176" alt="Base de conhecimento"><br><a href="https://museai.ltd/assets/screenshots/en/knowledge.webp">Base de conhecimento</a></td>
  </tr>
</table>

<details>
<summary>Ver mais capturas</summary>

<table align="center">
  <tr>
    <td align="center"><img src="screenshots/readme/en/assistants.jpg" width="176" alt="Gerenciamento de assistentes"><br><a href="https://museai.ltd/assets/screenshots/en/assistants.webp">Gerenciamento de assistentes</a></td>
    <td align="center"><img src="screenshots/readme/en/resources.jpg" width="176" alt="Recursos e ferramentas"><br><a href="https://museai.ltd/assets/screenshots/en/resources.webp">Recursos e ferramentas</a></td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/readme/en/automation.jpg" width="176" alt="Automação"><br><a href="https://museai.ltd/assets/screenshots/en/automation.webp">Automação</a></td>
    <td align="center"><img src="screenshots/readme/en/settings.jpg" width="176" alt="Configurações"><br><a href="https://museai.ltd/assets/screenshots/en/settings.webp">Configurações</a></td>
  </tr>
</table>

</details>

---

## Download e instalação

O Mulin requer Android 8.0 (API 26) ou mais recente. Escolha o APK do seu dispositivo nos arquivos anexados à versão mais recente do GitHub ou baixe pelo site oficial.

| Seu dispositivo | Qual APK escolher | Observações |
| --- | --- | --- |
| A maioria dos celulares Android recentes | `arm64-v8a` | Para a maioria dos celulares ARM de 64 bits |
| Dispositivo ARM antigo de 32 bits | `armeabi-v7a` | Somente para ARM de 32 bits |
| Arquitetura desconhecida ou emulador x86/x86_64 | `universal` | Inclui várias arquiteturas e ocupa mais espaço |

- [Versão mais recente no GitHub](https://github.com/Zer0Qing/Mulin/releases/latest)
- [Página oficial de download](https://museai.ltd/download/)

Antes de atualizar, faça backup dos dados locais e instale um APK assinado com a mesma chave do aplicativo instalado.

---

## Início rápido

1. **Conecte um modelo.** Adicione um provedor na configuração inicial ou nas configurações de modelos e provedores. Informe a chave de API se necessário, teste a conexão e atualize a lista de modelos.
2. **Escolha a tela inicial.** Nas configurações de aparência, selecione abas ou gaveta para encontrar assistentes, conversas e grupos.
3. **Envie uma mensagem.** Faça uma pergunta em uma conversa comum, crie um grupo de assistentes ou importe um documento para uma base de conhecimento.
4. **Ative as ferramentas quando precisar.** Configure as permissões ou baixe os recursos necessários para automação, scripts ou transcrição offline.

> Você também pode abrir o guia nos ajustes do aplicativo.

---

## Dados do dispositivo e conexões externas

| | No dispositivo | Quando um serviço externo é usado |
| --- | --- | --- |
| Conversas, memória e bases de conhecimento | Ficam no dispositivo por padrão | Solicitações ao modelo escolhido podem incluir mensagens, trechos ou anexos relevantes |
| Busca e arquivos | Bases novas oferecem busca offline por palavras-chave | Embeddings na nuvem e busca na web usam os serviços configurados |
| Tarefas e backups | Consulte registros e exporte backups locais | Canais, dispositivos pareados e backups na nuvem se conectam após a configuração |

---

## Stack e módulos

| Área | Tecnologia |
|---|---|
| Linguagem e UI | Kotlin · Jetpack Compose · Material 3 |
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

Use JDK 21, Android SDK Platform 36 e as versões do NDK e do CMake configuradas no projeto.

```bash
git clone https://github.com/Zer0Qing/Mulin.git
cd Mulin

./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

Para gerar um pacote de distribuição assinado, configure `keystore.properties` e informe os dados da versão.

```powershell
./gradlew :app:assembleRelease "-PversionName=<x.y.z>" "-PversionCode=<number>"
python ci/script/validate_release_apks.py --apk "app/build/outputs/apk/release/*.apk"
```

---

## Contribuir

Relatos de problemas, plugins e traduções são bem-vindos. Leia o guia de contribuição e execute as verificações e os testes relevantes antes de abrir um PR.

- [Guia de contribuição](CONTRIBUTING.md) · [Segurança](SECURITY.md) · [Documentação de plugins](docs/plugin/)

---

## Apoio e contato

O Mulin é gratuito, tem código aberto e manutenção independente. Compartilhe sua experiência em um grupo ou nas discussões do GitHub. O apoio é voluntário.

<p align="center">
  <img src="art/support/wechat-pay.png" width="180" alt="WeChat Pay">
  <img src="art/support/alipay.jpg" width="180" alt="Alipay">
  <img src="art/support/wechat-group.jpg" width="180" alt="Grupo no WeChat">
  <img src="art/support/qq-group.jpg" width="180" alt="Grupo no QQ">
</p>

<p align="center">
  <a href="https://museai.ltd">Site oficial</a> · <a href="art/support/qq-group.jpg">Código QR do grupo de QQ</a> · <a href="https://github.com/Zer0Qing/Mulin/discussions">Discussões no GitHub</a> · <a href="assets/readme/social-preview.png">Imagem para compartilhar</a>
</p>

---

## Licença

O Mulin é distribuído sob a Licença Pública Geral GNU, versão 3 ou posterior. [LICENSE](LICENSE) · [NOTICE](NOTICE)
