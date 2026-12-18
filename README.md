# Bloqueador Instagram

App Android para diminuir o uso do Instagram, bloqueando o Reels.

## O que o app faz

- **Bloqueia o Reels sempre, desde o primeiro clique.** Ao abrir a tela de
  Reels do Instagram, o vídeo é pausado na hora (um clique no próprio nó
  do player, ou no botão de pausa quando o Instagram expõe um) e aparece
  uma mensagem em tela cheia. A mensagem fica na tela até você tocar no
  botão "Voltar para o início", que volta para a página inicial do
  Instagram (o feed). Não há retorno automático. O bloqueio só dispara
  quando o ícone do Reels estiver ativado na barra inferior **e** o
  visualizador estiver de fato aberto (cabeçalho "Reels" ou coluna de
  ações na lateral) — e, por ativação, a mensagem aparece **apenas uma
  vez**: depois que dispara, não dispara de novo enquanto o Reels
  continuar ativado, mesmo que os sinais oscilem. Se outra aba estiver
  selecionada (Página inicial, Buscar, Criar, Direct ou Perfil), nada
  acontece — por isso a caixa de entrada de DMs e o feed não disparam o
  bloqueio. Uma nova ativação (tocar na aba Reels de novo, abrir um Reel
  de novo) rearma e pode bloquear de novo.
- **Bloqueio instantâneo ao tocar na aba Reels.** O app observa o toque e
  a seleção da aba Reels da barra inferior e dispara o bloqueio na hora,
  antes mesmo de a tela terminar de abrir. A checagem periódica (a cada
  ~150 ms) é a rede de segurança: ela confirma o visualizador e pausa o
  vídeo assim que ele aparece.
- **Timer da sessão atual no topo da tela.** Enquanto o Instagram estiver
  aberto, uma barrinha no topo mostra há quanto tempo começou a sessão
  atual (HH:MM:SS). A contagem zera quando o Instagram sai do primeiro
  plano. O fundo da barrinha muda com o tempo: preto até 1 minuto,
  amarelo de 1 a 3 minutos e vermelho a partir de 3 minutos.
- **Buscar atualizações dentro do app.** Na tela principal, o botão
  "Buscar atualizações" consulta a última release no GitHub e, se houver
  versão nova com APK, baixa e abre o instalador do Android. A internet
  só é usada quando você toca nesse botão.
- **Chave para ligar/desligar o bloqueio** na tela principal do app.

Mensagem de bloqueio:

> Reels bloqueado. Você escolheu passar menos tempo aqui.

## Como funciona

O app usa um `AccessibilityService` (`ReelsBlockerService`), que observa
as janelas do sistema:

1. Quando o Instagram (`com.instagram.android`) vem para o primeiro plano,
   a sessão começa e o timer aparece.
2. A cada mudança de conteúdo da janela (no máximo uma checagem a cada
   ~150 ms), o app avalia a árvore de acessibilidade (ver
   `ReelsDetector.kt`, função `evaluate`): o bloqueio só pode disparar
   quando os três critérios se cumprem ao mesmo tempo — a aba "Reels"
   está selecionada na barra inferior, nenhuma outra aba está selecionada
   (veto: Página inicial, Buscar, Criar, Direct ou Perfil; se a árvore
   relatar Reels e outra aba selecionados ao mesmo tempo, o veto vence)
   e há sinal positivo do visualizador (cabeçalho "Reels" no topo da
   tela, ou coluna vertical de ações na lateral direita). O app também
   observa o toque e a seleção da aba Reels (`TYPE_VIEW_CLICKED` e
   `TYPE_VIEW_SELECTED`), para bloquear na hora, antes de a tela
   terminar de abrir — um toque real na aba é uma nova ativação e
   rearma a trava; a seleção respeita a trava, porque também pode ser
   disparada pelo sistema ao redesenhar a barra.
3. Ao detectar, o app pausa o vídeo clicando no próprio nó do player
   (botão de pausa, quando existe; senão, um clique na superfície do
   vídeo) e mostra o overlay de bloqueio (tipo `TYPE_ACCESSIBILITY_OVERLAY`,
   que não precisa da permissão de sobreposição). Se o vídeo abrir depois
   do toque na aba, a checagem periódica pausa de novo assim que o
   visualizador aparece. A mensagem fica na tela até o usuário tocar em
   "Voltar para o início": o app clica na aba "Página inicial" da barra
   inferior (`ReelsDetector.clickHomeTab`) e, se ela não for encontrada,
   usa o botão voltar do sistema (`GLOBAL_ACTION_BACK`). Depois do
   retorno, a trava **não** é liberada na hora: é a próxima checagem que
   libera, quando vê outra aba selecionada — assim um sinal "grudado"
   do visualizador na árvore não re-bloqueia sozinho. A trava também é
   liberada quando o Instagram sai do primeiro plano. Durante a
   transição de retorno, o app pausa a detecção por 2 segundos.
4. O timer usa um overlay do tipo `TYPE_APPLICATION_OVERLAY` e precisa da
   permissão "Exibir sobre outros apps".

Nada é enviado para lugar nenhum: toda a detecção acontece no aparelho. O
serviço só lê a janela ativa quando o pacote é o Instagram, e só procura
pela aba "Reels".

## Como instalar

1. Baixe o APK da [release mais recente](../../releases) (arquivo
   `app-debug.apk`).
2. No celular, abra o APK e permita a instalação de fontes desconhecidas
   quando o Android pedir.
3. Abra o app **Bloqueador Instagram** e faça as duas ativações que ele
   pede:
   - **Serviço de acessibilidade:** Configurações → Acessibilidade →
     Serviços instalados → Bloqueador Instagram → ativar. É ele que
     detecta o Reels.
   - **Exibir sobre outros apps:** permita quando o app pedir. É ela que
     mostra o timer no topo. Sem ela, o bloqueio continua funcionando,
     mas o timer não aparece.
   - **Android 13 ou mais novo, APK instalado fora da Play Store:** se o
     botão do serviço de acessibilidade estiver cinza ou aparecer
     "configuração restrita", vá em Configurações → Apps → Bloqueador
     Instagram → ⋮ (três pontinhos) → **Permitir configurações
     restritas** e volte para ativar o serviço.
4. Pronto: abra o Instagram e toque num Reels para testar.

## Permissões e por que cada uma é pedida

| Permissão | Para quê |
|---|---|
| Serviço de acessibilidade | Detectar quando o Instagram está em primeiro plano e quando a tela de Reels está aberta. Sem ele, nada funciona. O serviço também declara a capacidade de "realizar gestos" (`canPerformGestures`), usada só como último recurso para pausar o vídeo com um toque no centro da tela, e de ler a lista de janelas, para saber se o Instagram ainda está na frente. |
| Exibir sobre outros apps (`SYSTEM_ALERT_WINDOW`) | Mostrar o timer da sessão no topo da tela enquanto o Instagram está aberto. |
| Internet (`INTERNET`) | Só para o botão "Buscar atualizações" consultar a última release no GitHub. Nada mais no app usa internet. |
| Instalar apps desconhecidos (`REQUEST_INSTALL_PACKAGES`) | Instalar o APK baixado pelo botão "Buscar atualizações". O Android pede a confirmação na hora de instalar. |

O app não pede acesso a arquivos, a contatos nem a notificações.

## Limitações conhecidas

- **Não dá para desativar de verdade o botão Reels do Instagram.**
  Nenhum app consegue desativar o botão de outro app. O equivalente que
  este app faz é o bloqueio instantâneo: ao tocar na aba Reels, o vídeo
  é pausado e a mensagem aparece na hora — o Reel nunca chega a tocar
  de verdade. Também não há overlay por cima do botão (seria frágil:
  a posição muda entre aparelhos e versões do Instagram).
- **A pausa depende de acertar o player.** O app pausa o Reels clicando
  no próprio nó do player (botão de pausa, quando o Instagram expõe um;
  senão, a superfície do vídeo) e tenta de novo a cada checagem enquanto
  o visualizador estiver aberto. O gesto no centro da tela é só o último
  recurso, com callback e uma nova tentativa se for cancelado. Se o
  visualizador demorar para abrir depois do toque na aba, o vídeo pode
  tocar brevemente com áudio até a checagem pausar — a pausa depende do
  comportamento do Instagram e precisa de teste no aparelho.
- **A detecção de Reels é heurística.** Ela depende da interface atual do
  Instagram: a aba "Reels" selecionada na barra inferior, nenhuma outra
  aba selecionada (veto) e sinal positivo do visualizador (cabeçalho
  "Reels" no topo, ou coluna vertical de ações na lateral direita). O
  teste no aparelho mostrou que o estado "aba Reels selecionada" fica
  marcado na árvore mesmo no feed e nas DMs — por isso ele voltou a ser
  condição necessária (combinado com o visualizador), e não suficiente
  sozinho. Se o Instagram mudar a interface — o cabeçalho, os rótulos
  das ações ou a forma de indicar a seleção — o bloqueio pode parar de
  disparar ou disparar no lugar errado. Nesse caso, a heurística em
  `ReelsDetector.kt` precisa de ajuste.
- **A detecção foi feita de forma conservadora:** na dúvida, o app não
  bloqueia, para não bloquear o feed por engano. Por isso, algum formato
  novo de Reels pode escapar. E a mensagem aparece **uma vez por
  ativação**: se os sinais oscilarem enquanto o Reels continuar ativado,
  o bloqueio não dispara de novo — só uma nova ativação (tocar na aba
  Reels de novo, abrir um Reel de novo) rearma a trava.
- **O toque na aba Reels nem sempre gera evento de clique.** A aba do
  Instagram pode não disparar `TYPE_VIEW_CLICKED`; por isso o app observa
  também a seleção da aba (`TYPE_VIEW_SELECTED`) e a checagem periódica
  rápida (~150 ms) pega a abertura do visualizador mesmo sem o evento.
  Se o clique não for detectável, a detecção rápida compensa.
- **"Buscar atualizações" precisa de uma release publicada.** O botão
  consulta a última release do repositório no GitHub; enquanto não houver
  nenhuma release, ele responde que não há atualização. Quando houver,
  o download abre o instalador do Android — a instalação sempre pede a
  sua confirmação, não existe instalação silenciosa fora da Play Store.
  A comparação é pelo nome da versão da tag (ex.: v0.1.2), porque a API
  de releases não expõe o versionCode.
- **Testado no celular (POCO X6 Pro 5G).** v0.1.0: o bloqueio funcionou,
  e o teste revelou três bugs: o timer resetava (qualquer janela de
  sistema/teclado ou os próprios overlays do app zeravam a sessão), a
  mensagem sumia sozinha (uma checagem negativa isolada escondia o
  overlay) e o retorno ia para a tela inicial do telefone em vez do
  feed do Instagram. A v0.1.2 juntou as correções com a pausa do vídeo,
  a mensagem persistente, o bloqueio instantâneo na aba Reels, o timer
  com cores e o botão de atualizações. O teste da v0.1.2 confirmou que
  o timer conta sem resetar e fica amarelo a partir de 1 min, mas
  revelou três problemas novos: a mensagem disparava no feed e na caixa
  de entrada de DMs (a aba Reels ficava marcada como selecionada na
  árvore mesmo fora do visualizador), o vídeo não pausava (o toque no
  centro caía no feed quando o visualizador ainda não tinha aberto, e
  não havia confirmação nem nova tentativa) e o bloqueio instantâneo ao
  tocar na aba Reels não disparou (a aba pode não gerar evento de
  clique). A v0.1.3 corrige os três: detecção só com sinal positivo do
  visualizador, pausa por ação direta no nó do player com nova tentativa,
  e observação da seleção da aba além do clique, com checagem periódica
  rápida (~150 ms). O teste da v0.1.3 (foto de 20:22) mostrou que a
  mensagem ainda apareceu na caixa de entrada de DMs — o falso positivo
  persistiu. A v0.1.4 aplica a regra nova do Jack: o bloqueio só dispara
  com o ícone do Reels ativado **e** o visualizador confirmado, com veto
  por qualquer outra aba selecionada (na dúvida, não bloqueia) e com a
  mensagem aparecendo apenas uma vez por ativação (trava liberada só
  quando o Reels deixa de estar ativado). A tela principal agora mostra
  a versão instalada ("Versão 0.1.4"), para saber pelo celular qual
  build está testando. Tudo isso ainda precisa de teste no aparelho.
- O timer mostra o tempo da **sessão atual** (desde que o Instagram veio
  para o primeiro plano). Não há limite diário nem histórico de uso.
- O app depende do serviço de acessibilidade estar ativo. O Android pode
  desligar serviços de acessibilidade após atualizações do sistema ou
  otimizações agressivas de bateria; se o bloqueio parar de funcionar,
  confira na tela do app se o serviço continua ativo.

## Novidades da v0.1.5

Correções a partir de um vídeo de teste no aparelho:

- **A mensagem e o timer não ficam mais na tela inicial do Android.** Antes,
  se você saísse do Instagram enquanto a mensagem de bloqueio estava na
  tela, o overlay e o contador continuavam por cima do launcher. Agora a
  saída do Instagram é reconferida logo depois da troca de janela, por um
  vigia a cada 1 s e quando a tela apaga.
- **A mensagem não aparece mais ao abrir a aba Buscar** (nem outras abas).
  O toque/seleção só conta se for na própria aba Reels, e o veto por outra
  aba passou a reconhecer rótulos longos como "Search and Explore" e
  "Messages, 10 unread" (a aba de mensagens com contador de não lidas era
  a causa provável do falso positivo na caixa de entrada).
- **A pausa do vídeo ficou mais confiável.** O gesto de toque estava
  desligado por falta da declaração `canPerformGestures` no serviço; a pausa
  por nó agora cai para o gesto quando o clique não é aceito; o overlay deixa
  o toque passar só durante o gesto; e a pausa acontece no máximo uma vez
  por bloqueio, porque o toque no vídeo alterna pausa/reprodução.
- **Compilação automática.** O workflow `.github/workflows/build.yml`
  compila o APK de debug a cada push e o disponibiliza em Actions →
  execução → Artifacts.

## Compilar do zero

Pré-requisitos: JDK 17, Android SDK (API 34, build-tools 34.0.0) e
Gradle 8.5.

```bash
gradle assembleDebug
```

O APK sai em `app/build/outputs/apk/debug/app-debug.apk`.

Observação: o repositório não inclui o `gradle/wrapper/gradle-wrapper.jar`,
então `./gradlew` não roda até ele ser gerado. Rode `gradle wrapper
--gradle-version 8.5` uma vez (com o Gradle instalado) e faça commit do
`gradle-wrapper.jar`, ou abra o projeto no Android Studio, que faz isso.
Sem nada disso, o workflow do GitHub Actions compila o APK por você.

## Stack

- Kotlin, `targetSdk 34`, `minSdk 26`
- Android Gradle Plugin 8.2.2, Gradle 8.5
- Sem bibliotecas de rede ou analytics
