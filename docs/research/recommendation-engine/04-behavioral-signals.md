# Sinais comportamentais: o que existe, o que se perde, o que falta

Resposta à pergunta "quais informações já coletamos e não aproveitamos". A coluna **no motor**
é o que importa: um sinal só vale se chega ao ranqueador.

## 1. Inventário

### 1.1 Sinais que o motor usa hoje

| sinal | onde está | no motor | granularidade |
|---|---|---|---|
| reprodução ≥ 1 s | `play_events` | sim | por faixa |
| tempo tocando | `play_events.playedMs` | sim | monotônico, seek não infla |
| razão de conclusão | `play_events.completionRatio` | sim | 0..1 |
| skip cedo | `play_events.skippedEarly` | sim | 1–30 s e < 50 % |
| repetição imediata | `play_events.repeated` | sim | só a faixa anterior |
| hora do dia | recalculado de `startedAtMs` | sim | 8 buckets de 3 h |
| rejeição explícita | `track_feedback.state = DISLIKED` | sim | por faixa |
| artista bloqueado | `_excludedArtistKeys` (prefs) | sim (filtro) | por artista |

É isso. Oito sinais, todos mediados por reprodução.

### 1.2 Sinais que existem no app e **não** chegam ao motor

| sinal | onde está | por que importa | esforço para ligar |
|---|---|---|---|
| favoritar/desfavoritar | `favorites` (Room) | é o rótulo positivo mais confiável que existe | trivial |
| curtida remota (conta) | `TrackLikesManager` | favorito confirmado dos dois lados | trivial |
| adicionar/remover de playlist | `playlist_entries` | intenção durável, mais forte que conclusão | pequeno |
| adicionar/remover da fila | `PlaybackController` | intenção sobre a sessão | pequeno |
| download/exclusão | `OfflineDownloadManager` | compromisso de consumo repetido | pequeno |
| busca manual e escolha no resultado | `_recent` (prefs), `SearchScreen` | descoberta ativa, o sinal mais informativo sobre intenção | médio |
| abrir artista/álbum | navegação | exploração de discografia | medio |
| audição completa de álbum | derivável de `play_events` + ordem | intenção de álbum vs faixa solta | pequeno |
| nível de disco/offline | `offlineOnlyMode` | contexto de consumo | trivial |
| saída por Android Auto | `Media3Transport` | consumo passivo, provavelmente peso menor | pequeno |
| troca de qualidade/fonte | `activeAudioProvider` | explica interrupção, não gosto | pequeno |
| falha de reprodução | `PlaybackRecoveryPolicy`, `onAudioResolutionFailed` | **contamina skip como rejeição** (H8) | médio |

O item mais grave da tabela não é o que falta: é a **falha de reprodução**, que hoje entra no
perfil como rejeição musical.

### 1.3 Sinais que não existem e deveriam existir

| sinal | por que é necessário |
|---|---|
| **impressão** (o que foi mostrado e não escolhido) | sem isso não há taxa de aceitação, e sem taxa de aceitação não há bandit honesto |
| **origem da escolha** (manual vs motor) | separa "esta recomendação funcionou" de "esta música é boa" |
| **estratégia que gerou o candidato** | permite aprender qual estratégia funciona para você |
| **posição na fila e posição na fonte** | mede viés de posição e preserva o rank do YTM |
| **id de sessão** | agrupa a audição em blocos, base de qualquer modelo de sessão |
| **motivo do encerramento** (usuário, falha, interrupção, fim natural) | impede confundir interrupção com rejeição |
| **conta** (`accountScope`) | sem isso, duas contas viram um perfil (H10) |
| **gravação canônica** (não `trackId`) | o mesmo som em dois uploads divide o aprendizado (H11) |

## 2. O que o Wave consegue distinguir hoje

Pergunta prática: dado o que está gravado, o motor sabe *por que* você saiu da faixa?

| situação | distinguível? | como/por quê |
|---|---|---|
| não gostei da música | parcialmente | skip cedo, sem contexto de falha |
| já ouvi demais | **não** | não há contagem por janela curta no evento |
| gosto, mas não agora | **não** | indistinguível de "não gostei" |
| interrompi a sessão | **não** | sem marcação de encerramento |
| recebi uma chamada | **não** | foco de áudio perdido não é registrado |
| desconectei o Bluetooth | **não** | idem |
| perdi o foco de áudio | **não** | idem |
| música indisponível | parcialmente | não gera evento se falhar antes de 1 s; gera skip se falhar depois |
| falha de conexão | **não** | idem |
| erro do provedor | **não** | idem |
| troca de qualidade | **não** | `activeAudioProvider` existe, não é gravado |
| falha na resolução de fonte | **não** | `PlaybackRecoveryPolicy` não conversa com o rastreador |
| processo encerrado | **não** | |
| interrupção do sistema | **não** | |

Cinco de catorze. E os quatro "parcialmente" são todos do mesmo tipo: o motor vê um skip e não
sabe se foi você ou o aparelho.

## 3. Taxonomia proposta

Enums fechados, persistidos como `TEXT`, sem migração destrutiva — os campos novos entram com
`ALTER TABLE ... ADD COLUMN` e valor padrão, e eventos antigos ficam com `UNKNOWN`.

```kotlin
enum class PlayOrigin { USER_PICK, USER_QUEUE, RECOMMENDATION, AUTOPLAY, CONTINUATION, UNKNOWN }
enum class EndReason { NATURAL_END, USER_NEXT, USER_SKIP, SOURCE_FAILURE, NETWORK_FAILURE,
                       INTERRUPTED_AUDIO_FOCUS, PROCESS_DEATH, UNKNOWN }
enum class Surface { HOME, SMART_RADIO, AUTOPLAY, PLAY_SIMILAR, STATION, GENRE, LIBRARY,
                     SEARCH, PLAYLIST, ALBUM, ARTIST, OFFLINE, UNKNOWN }
```

O evento completo passa a ter: `playOrigin`, `endReason`, `surface`, `sessionId`,
`accountScope`, `recordingKey`, `queuePosition`, `sourceRank`, `strategyId`.

### Modelo de confiança do sinal

O erro a evitar é tratar todo evento como rótulo binário. Cada evento carrega um peso e uma
confiança, e o perfil usa os dois:

| evento | polaridade | peso | confiança | regra |
|---|---|---|---|---|
| conclusão ≥ 0,95, `NATURAL_END` | + | 1,0 | alta | ouviu de verdade |
| conclusão ≥ 0,80 | + | 1,0 | alta | |
| conclusão ≥ 0,80 e repetição | + | 1,3 | alta | |
| 0,50 ≤ conclusão < 0,80 | + fraco | 0,5 | média | pode ser pressa |
| favoritar durante/após | + | 1,5 | alta | rótulo explícito |
| adicionar a playlist | + | 1,3 | alta | intenção durável |
| download | + | 1,4 | alta | compromisso |
| `USER_SKIP` antes de 30 s | − | 1,0 | alta | rejeição do que estava tocando |
| `USER_NEXT` depois de 50 % | − fraco | 0,3 | média | pode ser "próxima" |
| rejeição explícita (polegar) | − | 1,6 | alta | rótulo explícito |
| `SOURCE_FAILURE`, `NETWORK_FAILURE` | **neutro** | 0 | — | **nunca** é rejeição |
| `INTERRUPTED_AUDIO_FOCUS`, `PROCESS_DEATH` | **neutro** | 0 | — | |
| `NATURAL_END` com 100 % e app em background | + fraco | 0,6 | média | pode ser "deixei tocando" |

Regra estrutural: **falha e interrupção nunca geram peso negativo**. Hoje geram (−0,45), e é a
correção de maior impacto por linha de código alterada.

## 4. Minimização, retenção e privacidade

O que já está certo e não deve mudar:

- sessão privada marca a entrada inteira e nenhum destino é escrito
  (`ListeningSessionTracker.kt:68-71`, `MusicModel.kt:1634-1640`);
- retenção limitada a 10 000 eventos (`LocalLibrary.kt:179`);
- não há rastreador nem identificador de usuário;
- exportação de perfil em JSON exclui cookies e chaves (`MusicModel.kt:2037-2061`);
- `clearTasteProfile` existe e apaga eventos e feedback (`MusicModel.kt:2063-2068`).

O que adicionar junto com os sinais novos:

1. **`sessionId` não pode ser derivado de nada externo** — um contador local basta. Não usar
   horário de início como identificador, para não permitir correlação entre exportações.
2. **Retenção por classe de dado**: `play_events` 10 000; impressões, se entrarem, com janela
   curta (7 dias) e sem conteúdo — só `trackId`, `surface`, `strategyId`, resultado.
3. **Impressão só local e só agregada.** Não faz sentido guardar "você viu esta capa às 14h32";
   faz sentido guardar "a estratégia X recebeu 12 impressões e 3 aceitações".
4. **Toda integração externa opcional** continua opt-in e por conta: Last.fm e ListenBrainz não
   podem ser pré-condição de nada no motor.
5. **O histórico é do aparelho ou da conta?** Decisão explícita, hoje implícita: sem
   `accountScope`, o histórico é do aparelho. Se a decisão for "da conta", a migração precisa
   separar o que já existe.
