<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/logo.svg">
    <img alt="rebanho" src="art/logo-light.svg" width="440">
  </picture>
</p>

<p align="center"><a href="README.md">English</a> · <b>Português</b></p>

<p align="center">Cliente Android nativo para o <a href="https://github.com/herdrdev/herdr">herdr</a>: seus terminais e agentes do computador, no celular.</p>

---

O Rebanho conversa direto com o herdr-core do seu computador pelo SSH (`hc connect`) e mostra
spaces, terminais e agentes num painel pensado para telas altas como a do Galaxy Note 8. Os
terminais rodam num emulador nativo, com atalhos para o que mais se usa com agentes.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Painel com spaces e agentes" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Terminal com atalhos de permissão" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Um mod do celular" width="250">
</p>

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" alt="Aparência" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" alt="Catppuccin Mocha com o fundo de ovelhas" width="250">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" alt="Um tema claro" width="250">
</p>

## O que ele faz

- **Painel com spaces e agentes** lado a lado com o terminal (divisória ajustável), com o estado
  de cada agente: trabalhando, pedindo permissão, terminado.
- **Spaces e tabs novos** pelo celular: o ＋ ao lado de SPACES cria um space (nome, pasta, e um
  shell ou um agente como `claude`); o ＋ ao lado de um space adiciona uma tab nele. Com a janela
  do Herdr aberta naquele computador, ele aparece lá também, com nome, sem tirar você de onde está.
- **Vários servidores:** salve quantos computadores quiser e troque entre eles pela linha de
  conexão no topo do painel. Cada um guarda a sua própria chave confiada.
- **Terminal nativo** com barra de atalhos: Ctrl, Alt, Esc, Tab, setas, e as respostas
  comuns de permissão dos agentes (sim, sempre, não) quando eles pedem.
- **Mandar imagens** da galeria ou da câmera para o terminal.
- **Responder pela notificação:** sim, sempre, não ou uma resposta digitada, sem abrir o app.
  Enquanto os agentes trabalham, uma notificação fixa mostra há quanto tempo (Live Update no
  Android 16).
- **Caixa de mensagem:** "Depois" guarda a mensagem numa fila até o agente terminar; os prompts
  salvos ficam a um toque; digitar `/` sugere os comandos do agente; um botão de microfone dita o
  texto quando o celular tem reconhecimento de voz.
- **Ferramentas do terminal** (menu do terminal):
  - **Alterações de código:** o diff do repositório git do terminal, arquivo por arquivo, com
    "marcar como revisado", descartar, commit e push.
  - **Abrir um servidor local:** lista o que está escutando no computador (servidores de
    desenvolvimento primeiro) e abre no navegador do celular pela conexão SSH, sem expor na rede.
  - **Uso do Claude:** tokens por dia, projeto e modelo, lidos dos logs do Claude Code naquele
    computador.
  - **Reiniciar agente:** encerra um agente travado e o traz de volta na mesma conversa, ou antes
    pede que ele escreva um handoff e começa uma conversa nova a partir dele.
- **Dois terminais ao mesmo tempo** em telas largas ("Abrir ao lado" no menu do terminal): arraste a
  barra entre eles para redimensionar, toque nela para trocar de lugar ou empilhar um em cima do outro.
- **Diagnóstico** nas configurações: erros, travamentos e o log recente do app, para compartilhar pelo celular.
- **Widget e bloco de configurações rápidas** com quantos agentes precisam de você; tocar abre
  o que está pedindo.
- **Bloqueio do app** com digital, rosto ou PIN, pedido também antes de responder pela tela de
  bloqueio.
- **Reconecta na hora** quando a rede muda (Wi-Fi ↔ dados móveis).
- **Notificações com o app fechado** (opcional): por um app UnifiedPush como o
  [ntfy](https://ntfy.sh), cada computador avisa o celular quando um agente precisa de você.
- **Links e imagens:** tocar num link abre o navegador; tocar no caminho de uma imagem
  (`~/Desktop/tela.png`, `./out/grafico.png`) abre a imagem do computador em tela cheia, com zoom e
  compartilhamento.
- **Controle (gamepad):** A Enter · B Esc · X Tab · Y ⇧Tab · direcional/analógico setas ·
  L1/R1 terminal anterior/próximo · L2/R2 rolar · L3 Ctrl+C · R3 voltar ao fim ·
  Start atalhos · Select painel.
- **Mods do celular:** telas que você (ou um agente) escreve em qualquer linguagem e que rodam no
  computador. Veja abaixo.
- **Voz:** com o mod de voz num Mac, uma tecla de microfone na barra do terminal deixa você falar
  com o agente e ouvir uma resposta curta, um turno por vez ou numa chamada. Veja [`mods/voice/`](mods/voice/).
- **Aparência** (ícone de paleta no painel): 17 temas (Dracula, Nord, Tokyo Night, Catppuccin,
  Gruvbox, Solarized…), cor de destaque livre, fundo de cor, degradê, aurora, padrão (inclusive
  ovelhinhas) ou foto com desfoque, painéis translúcidos, fonte e cores do terminal, cursor,
  arredondamento, tamanho da interface e do texto, e cores avulsas de cada estado. Tudo muda ao
  vivo, tem um botão "surpreenda-me", e o tema vira um código para mandar a outra pessoa.

## Primeiro uso

Baixe o APK em [Releases](https://github.com/chagretes/rebanho/releases). O SHA-256 do
certificado que o assina é:

```
30:D9:83:15:60:5F:30:79:F3:93:F7:C4:74:57:53:ED:32:E4:96:7F:89:5E:4A:AD:37:9A:4F:AB:38:41:89:CB
```

1. No computador: instale o [herdr](https://github.com/herdrdev/herdr) (o comando `hc` precisa
   existir) e ligue o SSH (no macOS: **Login Remoto** em Ajustes do Sistema › Geral ›
   Compartilhamento; no Linux: `openssh-server`).
2. No app: escolha o computador entre os encontrados na rede (ou digite o host: IP, `nome.local` ou
   endereço do Tailscale) e o usuário.
3. Digite a senha do computador uma vez: o app entra com ela, adiciona a própria chave SSH em
   `~/.ssh/authorized_keys` e esquece a senha. Dali em diante usa só a chave. Se preferir não
   digitar a senha, "Ou adicione a chave à mão" mostra um comando para rodar no Terminal.
4. Na primeira conexão, confirme a impressão digital da chave do computador. Se ela mudar depois, o
   app avisa antes de conectar.

A chave privada fica no armazenamento do app, fora de backups. O app não fala com nenhum servidor
além do seu computador. A única exceção é o push com o app fechado, se você ligar: o nome e o
estado do terminal passam pelo app UnifiedPush que você escolher.

## Mods do celular

Cada mod é uma pasta em `~/.config/herdr-app/mobile/<nome>/` com um `mod.json` e um programa. O
app roda o programa pelo SSH, manda o pedido em JSON no stdin, e o programa responde a tela
inteira em JSON: seções, cartões, badges, abas e botões. O app desenha tudo com os próprios
componentes. Não há HTML nem código de interface.

- **＋ Novo mod** no painel: na primeira vez, o app prepara a pasta no computador com o guia
  (`AGENTS.md`) e um mod de exemplo. Depois, descreva o que quer e escolha **Criar com agente**: o
  app abre `claude`, `codex` ou `gemini` (o que estiver instalado) num terminal na pasta dos mods,
  com a tarefa escrita. Você acompanha pelo celular, e o mod aparece quando fica pronto.
- **✎** dentro de um mod pede uma mudança do mesmo jeito.
- O formato completo está em [`app/src/main/assets/modkit/AGENTS.md`](app/src/main/assets/modkit/AGENTS.md);
  o exemplo em [`modkit/exemplo/`](app/src/main/assets/modkit/exemplo/) usa todas as partes.

Os mods do celular são independentes dos mods do herdr desktop. Um mod pode existir só no
celular, ou reaproveitar um script de um mod do desktop.

Um mod com `"voice": true` recebe turnos de voz em vez de desenhar uma tela (veja "Voice mods" no
`AGENTS.md`). [`mods/voice/`](mods/voice/) é um para Macs com Apple Silicon: Whisper na entrada,
Kokoro na saída, instalado com poucos comandos.

## Idiomas

O app está em inglês, português, espanhol, francês e alemão. Ele segue o idioma do celular, e dá
para trocar em Configurações › Idioma (no Android 13 ou mais novo, também nas configurações de
idioma do sistema para cada app).

Os textos ficam em `app/src/main/res/values*/strings_*.xml` (`values/` é o inglês). Para
adicionar um idioma: copie os arquivos de `values/` para `values-<código>/` e traduza; depois
inclua o código em `L10n.LANGUAGES`, em `res/xml/locales_config.xml` e em
`resourceConfigurations` no `app/build.gradle.kts`. A ficha da loja fica em
`fastlane/metadata/android/<idioma>/`.

## Compilar

Requisitos: JDK 17 e o Android SDK (`local.properties` com `sdk.dir`, ou `ANDROID_HOME`).

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :protocol:test -PnoHc       # testes que não precisam de um herdr local
./gradlew :protocol:test              # inclui integração com o hc deste computador
```

Android 9 (API 28) ou mais novo. O build de release sai sem assinatura e é reproduzível: tem os
mesmos bytes do APK publicado, tirando a assinatura.

## iOS (prévia)

`ios/` tem uma versão nativa em SwiftUI com a mesma configuração, painel e terminal
(SwiftTerm sobre swift-nio-ssh). Ainda não tem mods, notificações nem temas, e o iOS
derruba a conexão quando o app sai da tela. Para compilar, precisa do Xcode 26 e do
[xcodegen](https://github.com/yonaskolb/XcodeGen):

```sh
cd ios
python3 scripts/strings.py   # os textos vêm das strings do Android
xcodegen generate
open Rebanho.xcodeproj
```

## Estrutura

| Módulo | O quê |
|---|---|
| `protocol/` | JSON-RPC do herdr-core, SSH (JSch), modelos, detecção de links e imagens. Kotlin puro, testável na JVM. |
| `terminal/` | Emulador de terminal do [Termux](https://github.com/termux/termux-app) (Apache 2.0), com pequenas mudanças. |
| `app/` | Interface em Jetpack Compose: painel, terminal, visualizador de imagens, mods, controle, voz. |
| `mods/voice/` | O mod de voz para o Mac (Python): fala para texto, o agente, texto para fala. |
| `art/` | Ícone e logo, desenhados por `art/brand.py`, que também gera o ícone do Android. |

## Licença

[Apache 2.0](LICENSE). O emulador em `terminal/` vem do Termux, também Apache 2.0; veja
[`terminal/NOTICE.md`](terminal/NOTICE.md).

As fontes do terminal em `app/src/main/assets/fonts/` (JetBrains Mono, Fira Code, IBM Plex Mono,
Source Code Pro, Space Mono, Victor Mono, Martian Mono) estão sob a
[SIL Open Font License 1.1](https://openfontlicense.org); a licença de cada uma está ao lado do
arquivo (`*.OFL.txt`).
