# Launcher Minimalista

Tela inicial do Android em estilo terminal CLI, com toque moderno:
relógio grande com segundos, atalhos grandes numerados e uma linha de
comando pronta para usar.

![Tela inicial](fastlane/metadata/android/pt-BR/images/phoneScreenshots/1.png)

## O que ele faz

- **80 comandos** no `help`: `ifconfig`, `ping`, `neofetch`, `battery`,
  `weather`, `timer`, `notes`, `calc` e muito mais.
- **18 temas** e todas as configurações editáveis por linha de comando
  (`config`, `shellrc`): cores, nome de usuário, prompt, fonte e
  tamanho dos atalhos.
- **Atalhos grandes personalizáveis**: inserir, excluir e restaurar
  (`add`, `rm`, `shortcut reset`).
- **Sugestões ao digitar**: comandos, subcomandos, aplicativos e
  telas de configuração, filtrando conforme você digita.
- **Teclado próprio** nas cores do tema, só na tela inicial, com botão
  visível para trocar para o teclado do Android.
- **Notificações ecoando na tela** como saída do terminal (opcional,
  só se você ativar o acesso nas configurações do sistema).
- **SMS direto pelo terminal**, sempre com prévia e confirmação
  digitada. O aplicativo não lê nem recebe SMS.

## Privacidade e segurança

- Sem anúncios, sem rastreadores, sem conta e sem bibliotecas de
  terceiros — só o framework do Android.
- Permissões sensíveis (contatos, localização, SMS, notificações) só
  são pedidas quando você usa o comando correspondente.
- O conteúdo das notificações fica só na memória do aparelho.
- Backup desativado e tráfego sem criptografia bloqueado.
- Política de privacidade: https://capuchowesley.github.io/Launcher-Minimalista/

## Requisitos

Android 8.0 (API 26) ou mais novo. Depois de instalar, defina o
Launcher Minimalista como tela inicial padrão nas configurações do
Android.

## Como compilar

```bash
./gradlew assembleDebug
```

O APK de depuração sai em `app/build/outputs/apk/debug/`.

Para compilar a versão de lançamento assinada, crie um arquivo
`keystore.properties` **fora** do repositório (ele está no
`.gitignore` e nunca deve ser enviado) apontando para a sua chave de
assinatura, ou use as variáveis de ambiente `KEYSTORE_FILE`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS` e `KEY_PASSWORD`:

```bash
./gradlew assembleRelease
```

## Dados do aplicativo

- Pacote: `com.wpcapucho.terminalhome`
- Versão atual: 2.4.2 (versionCode 13)
- Desenvolvedor: WESLEY CAPUCHO
- Contato: meuidwp@duck.com

## Licença

Copyright (C) 2026 WESLEY CAPUCHO

Este programa é software livre: você pode redistribuí-lo e/ou
modificá-lo sob os termos da Licença Pública Geral GNU (GNU General
Public License), versão 3, conforme publicada pela Free Software
Foundation. Veja o arquivo [LICENSE](LICENSE) para o texto completo.

Este programa é distribuído na esperança de que seja útil, mas SEM
NENHUMA GARANTIA; sem mesmo a garantia implícita de COMERCIALIZAÇÃO
ou ADEQUAÇÃO A UM DETERMINADO FIM.
