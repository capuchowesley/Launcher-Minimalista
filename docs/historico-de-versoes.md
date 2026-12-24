# Launcher Minimalista — aplicativo novo (v2.4.2)

Aplicativo criado do zero depois que as versões 1.3–1.4.0 do aplicativo
anterior quebraram a tela no Galaxy M55. Pacote
`com.wpcapucho.terminalhome`; instala ao lado do antigo e, a partir da
2.0.0, cada versão instala por cima da anterior mantendo atalhos,
notas e configurações.

## Teclado próprio do launcher (2.3.0, tamanho na 2.3.1, largura corrigida na 2.3.2, altura reduzida na 2.3.3 e na 2.3.4)

- **Foco automático**: tocar na linha de comando (cartão, prompt ou
  campo) já foca a entrada, com o cursor piscando no fim do texto e o
  teclado aberto pronto para digitar — sem segundo toque. Depois de
  enviar um comando, foco e teclado continuam abertos para o próximo.
  Voltar ao launcher pelo botão Home não abre o teclado sozinho.
- **Painel nas cores do tema**: o teclado é um painel dentro da
  própria tela inicial, acompanhando tema e cores individuais na
  hora. Não é um teclado do sistema (IME): não pede permissão de
  teclado e **não aparece em nenhum outro aplicativo** — nos outros
  apps você continua com o seu teclado de sempre.
- Layout QWERTY pt-BR: fileira de números, `qwertyuiop`,
  `asdfghjklç`, `zxcvbnm`, shift (toque duplo ou longo = caps lock),
  backspace (segurar apaga repetindo), espaço, enviar verde `↵` e
  página de símbolos (`?123`/`ABC`) com a pontuação de terminal
  (`. , / - _ : ; | $ ~ @ # % * + = ( ) [ ] { } < > ' " \ ! ? &`) e
  os acentos (`á é í ó ú â ê ô ã õ à`).
- Fileira utilitária: `tab` completa no contexto (comando,
  subcomando ou valor), `↑`/`↓` navegam o
  histórico, `limpar` apaga a linha e `⌄` fecha o painel (o botão
  voltar também fecha). Com o painel aberto, saudação/atalhos somem
  para a saída e a entrada caberem, como com o teclado do sistema.
- **Alternar**: `keyboard` mostra o modo; `keyboard builtin` é o
  painel próprio (padrão) e `keyboard system` usa o teclado do
  Android nesta tela (com o mesmo foco automático). Também vale
  `config set keyboard.mode builtin|system` (aparece em
  `config list` e `shellrc`).
- **Botão visível de troca (2.4.2)**: sem digitar comando — no
  painel próprio, o botão `⌨ android` na fileira utilitária
  (ao lado de `limpar`) fecha o painel e abre o teclado do
  Android na hora; com o teclado do Android ativo, o chip
  `⌨ launcher` acima da linha de comando volta ao painel do
  launcher. A troca mantém foco, texto e posição do cursor, e a
  escolha fica salva (mesma `keyboard.mode` dos comandos).
- **Tamanho (2.3.1, largura corrigida na 2.3.2, altura reduzida
  na 2.3.3 e na 2.3.4)**: o painel segue o padrão do teclado
  Samsung, com largura explícita de tela − 12dp (6dp de respiro
  de cada lado; numa tela de 393dp, painel de 381dp) e 6dp
  entre teclas. Nenhuma tecla fica cortada nas bordas.
  **Altura ajustável (2.3.4)**: `keyboard height baixa|normal|alta`
  (também `config set keyboard.height baixa|normal|alta`, em
  `config list`/`shellrc`/export/import). `baixa` é o padrão:
  utilitária de 30dp, números de 36dp, letras e fileira inferior
  de 46dp, margens verticais de 2dp, fonte de 20sp — painel de
  ~280dp. `normal` é a altura da 2.3.3 (~302dp) e `alta` a da
  2.3.2 (~334dp). `keyboard` sem argumento mostra modo, tamanho
  e altura.
  O placeholder da entrada é curto ("comando") para não ficar
  atrás do botão enviar com prompt longo.
  A fileira `asdfghjklç` mantém o `ç` (11 teclas, um pouco mais
  estreitas). Para o tamanho compacto da 2.3.0:
  `keyboard size normal` (voltar: `keyboard size grande`; também
  `config set keyboard.size grande|normal`).

## Sugestões contextuais de subcomandos (2.4.0)

Ao digitar um comando, a fileira de chips acima da entrada mostra
**todos os subcomandos dele** — e o próximo nível depois deles.
Exemplo: digite `config` (com ou sem espaço) e aparecem `list`,
`get`, `set`, `reset`, `export`, `import`; toque em `set` e
aparecem as chaves de configuração; toque em `theme` e aparecem os
18 temas. O mesmo vale para `theme` (temas + `list`/`current`/
`random`), `keyboard` (`builtin`/`system`/`size`/`height` e depois
`grande`/`normal`, `baixa`/`normal`/`alta`), `notifications`,
`flash`, `volume`, `brightness`, `bluetooth`, `wifi`, `music`,
`alias`, `notes`, `history`, `timer`, `sms`, `vibrate`, `help`
(nomes dos comandos) e `portscan` (a flag de autorização).
Digitar o começo filtra (ex.: `config s` mostra `set`), os chips
rolam na horizontal nas cores do tema, sem tirar o foco do cursor,
e a tecla `tab` do teclado próprio completa usando a mesma lógica.
Funciona com o teclado próprio e com o do sistema.

## Sugestões de aplicativos e configurações (2.4.1)

A mesma fileira de sugestões agora indica **tudo que pode ser
aberto** ao digitar. Comece a digitar o nome de um aplicativo ou de
uma configuração — já na primeira letra aparecem os comandos que
casam, depois os **aplicativos instalados** (chip com `↗`) e as
**telas de configuração** do Android (chip com `⚙ ... ↗`):
`wifi`, `bluetooth`, `tela`, `som`, `bateria`, `aplicativos`,
`notificações`, `acessibilidade`, `armazenamento`, `localização`,
`segurança`, `contas`, `data e hora`, `idioma`, `teclado` e mais.
Conforme você acrescenta letras, a lista filtra (sem diferenciar
maiúsculas nem acentos; prefixo do nome primeiro). Exemplos:
`w` indica WhatsApp; `con` indica Configurações e Contas;
`open y` indica YouTube.

- **Tocar** num chip de aplicativo/configuração abre na hora.
- **Enviar o nome exato** (ex.: `whatsapp`, `google maps`,
  `acessibilidade`) também abre. Comando conhecido tem prioridade
  (`wifi` continua sendo o comando). Nome ambíguo (ex.: `google`)
  lista as opções na saída em vez de abrir o errado.
- Depois de `open` as sugestões são aplicativos e configurações;
  depois de `apps`, os aplicativos (toque completa a busca).
- A tecla `tab` completa nome de aplicativo/configuração quando é
  a única opção ou há prefixo comum.
- A lista de aplicativos fica em cache na memória, atualizada em
  segundo plano ao abrir/voltar ao launcher, sem travar a
  digitação. A descoberta usa só apps lançáveis declarados no
  manifesto — sem `QUERY_ALL_PACKAGES` e sem permissão nova. Se o
  aparelho não tiver uma tela de configuração específica, o
  launcher avisa e abre as Configurações gerais.

## Etapa 3: notificações e SMS (interface igual)

Refinamentos da 2.2.1, sem mudar a tela:

- **Notificação como saída do terminal**: com a leitura opcional
  ativada (`notifications access`), cada notificação que chega
  aparece na tela do launcher como uma linha do terminal, ex.:
  `[14:32] whatsapp · Maria: oi, chegou?` — na hora se você estiver
  no launcher, ou ao voltar para ele (fila só em memória, até 20).
  Notificações do próprio launcher, contínuas (música tocando etc.)
  e repetições não ecoam. Para desligar:
  `config set notifications.echo false` (religar: `true`).
- **SMS direto do terminal**: `sms 11999998888 oi, tudo bem?` envia
  por trás, sem abrir o aplicativo de mensagens em nenhum momento;
  prévia, confirmação e resultado aparecem como saída do terminal.
  Número formatado também vale: `sms (11) 99999-8888 oi` ou
  `sms +55 11 99999 8888 oi`.

Novidades da etapa 3 (2.2.0):

- **Notificações do launcher**: `notifications` mostra o status e pede
  a autorização se faltar (o interruptor em Configurações → Apps →
  Launcher Minimalista → Notificações não fica mais cinza).
  `notifications test` e `notify [texto]` postam uma notificação;
  `notifications settings` abre a tela do sistema. O `timer` pede a
  permissão ao criar e posta notificação real ao terminar.
- **Leitura opcional**: `notifications access` explica e abre a tela
  do sistema para você ativar manualmente. Com o acesso ligado,
  `notifications list` lista as notificações ativas e
  `reply <n> <texto>` responde as que oferecem resposta rápida, com
  prévia e confirmação digitada. O conteúdo fica só na memória,
  nunca é salvo nem enviado pela rede, e você revoga quando quiser
  na mesma tela do sistema.
- **SMS direto**: `sms <número> <mensagem>` mostra a prévia
  (destinatário, texto e aviso de possível custo da operadora) e só
  envia depois que você digitar `confirmo` em até 60 segundos; a
  permissão de SMS é pedida só depois da confirmação. Para testar
  com segurança, envie primeiro para o seu próprio número.
  `sms`, `sms open [número]` e `sms <número>` abrem o app de
  mensagens. O app não lê nem recebe SMS.
- O `help` passou a listar **79 comandos** (80 com o `keyboard` da 2.3.0).

## Etapa 2: comandos completos (interface igual)

A interface é exatamente a da 2.0.1, validada no aparelho: status com
chip de tema clicável, relógio grande com segundos, atalhos em linhas
numeradas, meio da tela deslizando, chips e linha de comando fixos
embaixo. O que entra agora são os comandos do modelo, **sem o prefixo
TUI** (`tuiweather` virou `weather`, `tuixt` virou `xt`):

- `help` lista os comandos agrupados de A a Z; `help <comando>`
  detalha o uso.
- Rede: `ifconfig`, `ping` (ICMP real), `nslookup`, `whois`,
  `tcping`, `traceroute`, `myip`, `netstat`, `arp`, `lanscan`,
  `portscan` (limitado, exige `--confirmo-autorizacao`), `curl`,
  `htmlextract`, `rss`, `speedtest`, `search`, `weather` (Open-Meteo),
  `wifi`, `wifiinfo`.
- Sistema: `sysinfo`, `status`, `neofetch`, `battery`, `apps`, `open`,
  `uninstall`, `flash`, `volume`, `brightness`, `bluetooth`,
  `location`, `cntcts`, `call` (abre o discador), `music`, `timer`,
  `beep`, `vibrate`, `restart`, `refresh`, `exit`, `ctrlc`.
- Terminal: `ls`, `add`/`rm`/`pin`/`unpin`, `shortcut`, `alias`
  (persistente), `note`/`notes`, `calc`, `regex`, `echo`, `history`,
  `clear`, `pwd`, `whoami`, `date`, `time`, `share`, `shell`
  (explica por que shell arbitrário é desativado), `tutorial`,
  `about`, `changelog`, `bbman`, `devutils`, `donate`, `rate`, `xt`.
- **18 temas**: verde, ambar, gelo, claro, dracula, nord,
  solarized-dark, solarized-light, monokai, gruvbox, tokyo-night,
  catppuccin, matrix, rosa, roxo, laranja, monocromatico,
  alto-contraste. `theme list|<nome>|current|random`; o chip de tema
  alterna entre eles ao tocar.
- **Configuração total por linha de comando**: `config
  list|get|set|reset|export|import`, `shellrc`, `username`,
  `hostname` — usuário, host, formato do prompt, saudação, relógio
  12/24h e segundos, tamanho da fonte, cores individuais com
  validação `#hex` (`color.background`, `color.accent` etc.),
  mostrar/tamanho dos atalhos. Tudo aplicado na hora.


## Permissões

Normais: internet, estado da rede/Wi-Fi, vibração, lanterna.
Pedidas só quando o comando é usado: localização (`location`,
`weather` sem cidade), contatos (`cntcts`), Bluetooth
(`bluetooth`), notificações (`notifications`/`notify`/`timer`) e
envio de SMS (`sms`, só depois da confirmação); brilho
(`brightness`) usa o acesso especial de configurações do sistema.
A leitura de notificações é um acesso especial opcional, ativado
manualmente por você. Sem `QUERY_ALL_PACKAGES`, sem ligar sozinho,
sem ler/receber SMS, sem acessibilidade nem overlay.

## Como instalar

1. Baixe `launcher-novo-v2.4.2.apk` e instale por cima da versão
   anterior (não desinstale: suas configurações e atalhos ficam).
2. Confira `v2.4.2` na linha de status e toque na linha de comando:
   o cursor já fica na entrada e o teclado do launcher abre nas
   cores do tema. Para voltar ao teclado do Android nesta tela,
   toque em `⌨ android` na fileira utilitária do painel (ou
   `keyboard system`); para retornar, toque no chip
   `⌨ launcher` acima da linha de comando (ou `keyboard builtin`).
3. Tela inicial padrão: **Configurações → Aplicativos →
   Aplicativos padrão → App de tela inicial** → Launcher Minimalista.

Para voltar ao launcher anterior, repita o passo 3 escolhendo o
launcher da Samsung.

## Próximas etapas (testando cada uma)

1. Etapa 1: interface + básico. ✅ confirmada no aparelho
2. Etapa 2: comandos completos, temas e config por CLI.
3. Etapa 3: notificações (autorização, teste, timer, leitura
   opcional com resposta e eco no terminal) e SMS direto do
   terminal com prévia e confirmação. ✅
4. **2.3.0:** foco automático do cursor e teclado próprio do
   launcher nas cores do tema, só na tela inicial.
5. **2.3.1:** teclado próprio no padrão de tamanho do teclado
   Samsung (painel largo, teclas de 56dp, fonte 20sp);
   `keyboard size normal` volta ao compacto.
6. **2.3.2:** correção da largura do teclado grande
   (painel = tela − 12dp, sem teclas cortadas nas bordas) e
   placeholder da entrada encurtado.
7. **2.3.3:** teclado grande um pouco mais baixo
   (letras de 56dp para 50dp, painel de ~346dp para ~302dp),
   mantendo a largura corrigida.
8. **2.3.4:** teclado grande mais um pouco mais baixo
   (letras de 46dp, painel de ~280dp) e altura ajustável por
   comando: `keyboard height baixa|normal|alta`.
9. **2.4.0:** sugestões contextuais de subcomandos na
   fileira acima da entrada (config → set → chave → valor),
   com `tab` completando no contexto.
10. **2.4.1:** sugestões de aplicativos e telas de
    configuração ao digitar (primeira letra já indica o que pode
    abrir, filtrando a cada letra; toque abre, nome exato enviado
    também abre, ambíguo lista as opções).
11. **2.4.2 (esta):** botão visível para trocar de teclado —
    `⌨ android` na fileira utilitária do painel próprio e chip
    `⌨ launcher` acima da entrada no modo system, mantendo
    foco, texto e cursor; a escolha persiste.

## Segurança

Java puro, zero bibliotecas de terceiros, backup desativado, tráfego
sem criptografia bloqueado (rede só HTTPS; exceção avisada: `whois`
na porta 43), nenhum shell arbitrário — `ping` usa o binário do
sistema com host validado, sem passar por shell. Configurações,
notas e aliases ficam só no aparelho, em armazenamento privado.
`config export` avisa que inclui notas e configurações.

## Compilar

Android Studio: abra esta pasta e rode **Build → Build APK(s)**.
Linha de comando: `./gradlew assembleRelease` (JDK 17).
A assinatura de release lê `keystore.properties` fora do repositório
ou variáveis de ambiente `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`. Nenhuma senha fica no código-fonte.
