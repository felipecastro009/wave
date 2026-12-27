# Desempenho e privacidade

## 1. Orçamentos (metas declaradas)

Não há medição de desempenho do motor em aparelho nesta fase. Os números abaixo são **metas**;
a coluna de custo atual é medida onde indicado.

| operação | meta p95 | por quê |
|---|---|---|
| geração de fila (rádio, 5 seeds) | ≤ 2,5 s até a primeira faixa tocar | acima disso o usuário acha que travou |
| extensão do autoplay (1 seed) | ≤ 1,5 s | acontece em segundo plano, mas perto do fim da faixa |
| atualização do perfil | ≤ 8 ms | roda a cada evento |
| ranking local de 200 candidatos | ≤ 5 ms | CPU pura |
| abertura do app → Home com conteúdo | ≤ 400 ms | já resolvido por `HomeFeedDiskCache` |
| memória do motor | ≤ 15 MB | perfil + sessão + grafo |

## 2. O que foi medido

Porte fiel de `UserTasteProfile.compute` para Python 3.9, sem otimização:

| eventos | tempo por chamada |
|---|---|
| 1 000 | 1,97 ms |
| 5 000 | 8,43 ms |
| 10 000 | **15,72 ms** |

Comando e código em
[16](16-experiments-and-benchmarks.md#e1e3--comparação-de-ranqueadores-com-ablação). Escala linear, como
esperado de uma passada única com dois mapas.

**Estimativa para Kotlin/JVM em ARM**: 1 a 3 ms para 10 000 eventos, aplicando fator de 5 a 15×
sobre Python interpretado. É estimativa, não medição.

## 3. O risco real de desempenho: o perfil roda na thread principal

`MusicModel.kt:1925-1935` constrói o fluxo com `stateIn(viewModelScope, ...)` e **sem
`flowOn`**. Os operadores de `combine` herdam o contexto do coletor, que é o `viewModelScope`
(`Dispatchers.Main.immediate`). Ou seja: a cada evento novo de `play_events` — isto é, a cada
música — `UserTasteProfile.compute` percorre até 10 000 linhas na thread de UI.

Com 1–3 ms isso não trava nada hoje. Mas é O(n) sem teto real, na thread errada, e cresce com o
uso. A primeira correção é uma linha: `.flowOn(Dispatchers.Default)` antes do `stateIn`.

A segunda — perfil incremental — **não é a mesma coisa e não deve vir agora**. Um `apply(event)`
isolado não mantém resultados que dependem do tempo e de estado externo: decaimento por idade,
ordenação de artistas e faixas, bucket horário, mudança de `dislikes` e poda de linhas. Manter dois
caminhos de cálculo (incremental e reconstrução) é caro e divergente. Comece com **reconstrução
completa fora da thread principal** e só considere incremental se a medição no aparelho mostrar que
os 10 000 eventos custam de fato mais que o orçamento — coisa que os 15,72 ms medidos em Python
sugerem que não acontece.

Não é urgente; é dívida com juros baixos.

## 4. Cenários de volume

| escala | o que muda | decisão |
|---|---|---|
| 100 faixas | perfil vazio ou quase; tudo depende do YTM | nenhuma: é cold start, ver [17](17-evaluation-metrics.md) |
| 1 000 eventos | perfil já significativo; O(n) irrelevante | nenhuma |
| 10 000 eventos | teto atual de retenção | incremental obrigatório; teto mantido |
| 50 000 eventos | fora do teto | **não aumentar o teto sem incremental + índice** |
| 100 000 eventos | 10× o teto | só com perfil agregado materializado, não varredura |
| 1 M eventos (sintético) | não é caso do Wave | não projetar para isso |

O ponto de inflexão honesto é 10 000: acima disso, ou o perfil vira incremental de verdade, ou
o custo por evento cresce sem limite. Aumentar o teto "porque cabe" é como se chega a um app
que trava em aparelho de entrada.

## 5. Degradação e isolamento de falhas

O que já está certo:

- o motor nunca bloqueia o play (`startSmartRadio` gera antes de `playFrom`; falha → segue sem
  extensão);
- `withTimeoutOrNull` em todas as chamadas remotas do caminho de recomendação
  (`RadioGenerator.kt:39`, `Autoplay.kt:33`, `NowPlaying.kt:1873`);
- o autoplay cancela e recria o job quando o modo offline muda (`WavePlaybackRuntime.kt:381-393`);
- cache de disco do feed da Home é tolerante a arquivo corrompido (`runCatching` em
  `HomePersonalization.kt:331-356`).

O que falta:

| falta | consequência | correção |
|---|---|---|
| timeout no cálculo local | improvável hoje, mas sem teto | orçamento de tempo com fallback para a ordem da fonte |
| circuit breaker por fonte | se `recommendations` falhar sempre, cada recarga gasta 8 s | desabilitar a fonte por N minutos após M falhas |
| estado de erro visível | se o motor falhar, o usuário não sabe se é o app ou a rede | indicador discreto na superfície |
| recuperação após morte do processo | sessão reinicia, perfil é reconstruído do banco | já funciona; a sessão perdida é aceitável |

## 6. Privacidade

### O que já está certo e não deve regredir

- sessão privada impede qualquer escrita derivada daquela entrada
  (`ListeningSessionTracker.kt:68-71`, `MusicModel.kt:1634-1640`);
- nenhum rastreador, nenhum identificador de dispositivo no caminho do motor;
- exportação de perfil exclui cookies e chaves explicitamente (`MusicModel.kt:2037-2061`);
- exclusão do perfil é acessível ao usuário (`clearTasteProfile`, `MusicModel.kt:2063-2068`);
- retenção limitada e conhecida (10 000 eventos).

### O que a arquitetura proposta adiciona em risco, e o controle correspondente

| dado novo | risco | controle |
|---|---|---|
| `sessionId` | correlação entre exportações | contador local, nunca derivado de horário |
| `playOrigin` | nenhum novo (já se sabe o que tocou) | — |
| `endReason` | nenhum novo | — |
| impressão (`surface`, `strategyId`, resultado) | perfil de exposição | janela de 7 dias, agregada, sem conteúdo |
| `accountScope` | vincula histórico a uma conta | opcional; padrão "aparelho" |
| grafo de coocorrência | derivável do histórico que já existe | mesma retenção do histórico |

**A exclusão precisa cobrir o que passa a existir.** Hoje `clearTasteProfile` apaga eventos e
feedback (`MusicModel.kt:2063-2068`). Com impressão, pares de coocorrência, estado de sessão e
perfil incremental, uma limpeza que apague só as duas tabelas antigas deixa dados derivados vivos —
e reconstruí-los depois ressuscita o que a pessoa apagou. A operação de exclusão tem de ser
transacional e cobrir todas as tabelas derivadas na mesma transação, com teste que apaga, reconstrói
e confirma que nada voltou.

**Escopo de conta antes da migração.** As tabelas de pares e a de impressão não têm
`accountScope`, e a decisão entre perfil do aparelho e perfil da conta (Q5) continua aberta. Não
faz sentido criar a coluna na Fase 1 sem decidir a semântica: escolher depois significa migrar
duas vezes.

Nenhum desses dados sai do aparelho em nenhuma hipótese desta arquitetura.

### A regra que não deve ser flexibilizada

**Nenhuma feature de recomendação pode exigir conta, integração externa ou conexão.** Se exigir,
deixa de ser feature e vira condição de uso — e o Wave promete funcionar sem login.

## 7. Onde o custo realmente aparece

Não é no ranqueador (microssegundos). É em:

1. **rede**: cada recarga de autoplay é uma requisição ao InnerTube. O rádio com 5 seeds são 5.
   Reaproveitar resposta e cachear por seed reduz isso mais que qualquer otimização de CPU.
2. **banco**: `play_events` com índice em `startedAtMs` e `trackId`; consulta por janela, nunca
   `SELECT *` sem limite.
3. **bateria**: o `combine` que recalcula o perfil reage a cada emissão do Room. Com
   incremental, o custo por evento cai a O(1) e o wake-up de CPU deixa de importar.

A ordem de prioridade de otimização, se algum dia for necessária, é essa — e não o escore.
