# Recomendação baseada em sessão

## O que o experimento realmente mostrou

A primeira versão deste documento abria dizendo que a sessão era "a melhoria mais valiosa". A
ablação refutou isso e o número ficou registrado:

| variante | skip com gosto estável | skip depois de o gosto mudar |
|---|---|---|
| ranqueador atual | 7,6 % | 55,6 % |
| + perfil de sessão | **6,3 %** | **58,3 %** |

Somar sessão isoladamente melhora o cenário estável em 1,3 pp e **piora** o cenário de mudança em
2,7 pp. A razão é simples e vale entender: no instante em que o gosto vira, os últimos 20 eventos
ainda são do gosto antigo — a sessão chega atrasada justamente quando seria mais útil.

O que moveu o resultado pós-deriva foi outra coisa: novidade medida sobre o histórico inteiro
(55,6 % → 37,5 %), e a combinação dela com bloqueio de rejeições (21,5 %), ao custo de 45 % de
skip no cenário estável. Ver [16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado).

**Consequência**: o desenho de camadas abaixo continua sendo razoável e é de baixo risco, mas ele
não tem ganho demonstrado. Entra no roadmap como mudança a ser medida, com flag própria, e não
como prioridade por si mesma. Quem quiser o ganho maior paga o preço no cenário comum — e o
cenário comum é a maior parte da vida de quem usa o app.

## Camadas de perfil

| perfil | janela | decaimento | para que serve | custo |
|---|---|---|---|---|
| **sessão** | últimos 20 eventos ou 3 h | exp, meia-vida 8 eventos | responder ao "agora" | O(20) em memória |
| **curto** | 7 dias | meia-vida 7 d (já existe) | fase da semana | já calculado |
| **longo** | 180 dias | meia-vida 180 d (já existe) | identidade musical | já calculado |
| **saturação** | 50 últimas faixas | contagem, sem decaimento | evitar reexposição | O(50) |
| **contexto** | 8 buckets de 3 h | contagem histórica | hora do dia | O(1) |
| **descoberta** | derivado | — | quanto você aceita do que não conhece | O(1) |
| **rejeição** | sessão | expira com a sessão | não repetir o erro agora | O(64) hoje |

Não proponho "perfil de descoberta" e "perfil de contexto" como estruturas separadas: são
**estatísticas** derivadas dos outros, não perfis. Criar tabela para elas é o tipo de abstração
que o prompt original pede e que não paga o custo.

### Por que meia-vida de 8 eventos na sessão

Uma sessão média no Wave tem 10 a 20 faixas. Com meia-vida de 8 eventos, a faixa 10 posições
atrás pesa ~42 % da última; 20 atrás, ~18 %. Isso dá memória de "o que estamos ouvindo agora"
sem que a primeira faixa da sessão domine a vigésima. Não é um número medido — é uma escolha
declarada, coerente com o tamanho típico de sessão do app.

## Atualização incremental

```kotlin
internal class SessionTracker(
    private val window: Int = 20,
    private val satWindow: Int = 50
) {
    private val recent = ArrayDeque<PlayEventRow>(window)
    private val saturation = ArrayDeque<String>(satWindow)
    private val anchors = mutableListOf<String>()

    fun onEvent(e: PlayEventRow) { /* push, evict, update centroids */ }
    fun state(): SessionState { /* O(window), nunca O(histórico) */ }
}
```

A regra que evita o custo atual (L4): **nada na sessão varre a tabela**. O histórico só é lido
em reconstrução completa.

## Como cada situação pedida no prompt se detecta com sinal real

| situação | sinal que existe | detector |
|---|---|---|
| gosta de gospel, mas começou rock | sequência de eventos | divergência entre a **distribuição de artistas** dos 5 últimos e a dos 20 anteriores (o `related` não devolve gênero por faixa, então gênero não serve de eixo) |
| gosta de rock, mas quer acústico | título/versão | `RecordingVersion` já extrai "acústico/ao vivo"; contar a fração na sessão |
| explorando artista desconhecido | 3+ faixas do mesmo artista + novidade alta | flag de sessão `artistFocus` |
| ouvindo álbum de ponta a ponta | ordem das faixas + mesmo `record.id` | sequência contígua do mesmo álbum na ordem do disco |
| procurando nostalgia | faixas com `lastPlayedAt` antigo | fração de "esquecidas" na sessão |
| música infantil ocasional | gênero/artista fora do perfil com conclusão alta | `driftDetected` + conclusão alta |
| ouvindo para outra pessoa | conclusão alta, sem favorito, sem replay | conclusão alta com `explicit = 0` em sequência |
| rejeitando as atuais | 2+ skips seguidos | `rejectStreak` |
| mudou de estilo explicitamente | busca ou seed nova no meio da sessão | nova âncora manual |

O que o Wave **não** consegue detectar hoje, e não vai conseguir só com código: "outra pessoa"
e "chamada telefônica" se parecem com "não gostei" enquanto não existir `endReason`
([04](04-behavioral-signals.md#2-o-que-o-wave-consegue-distinguir-hoje)).

## Contaminação do perfil de longo prazo

Regra: **o evento entra no perfil longo com peso reduzido quando veio de sessão atípica.**

```
peso_longo(evento) = peso_base × (1 − 0,7 × atipicidade_da_sessão)
```

`atipicidade` = divergência entre o centroide da sessão e o do perfil longo, em [0, 1]. Uma
sessão de gospel dentro de um mês de rock entra com 30 % do peso: registra que aconteceu, sem
reescrever a meia-vida de 180 dias. Uma sessão atípica *recorrente* (três semanas de gospel)
não é atípica — a divergência cai conforme o perfil longo se move, o que é o comportamento
desejado.

## Alterar o futuro da fila sem mexer no que já foi mostrado

A peça existe morta no código: `DiversityEngine.frozenHorizonTailStart(currentIndex, queueSize,
frozenCount = 2)` (`DiversityEngine.kt:55-59`). Ligar significa:

1. em rejeição (skip cedo ou dislike), calcular `start = frozenHorizonTailStart(index, size)`;
2. remover de `queue[start..]` os candidatos do mesmo artista e do mesmo `strategyId`;
3. repor com o próximo melhor candidato de uma estratégia **diferente** da que falhou;
4. nunca tocar em `queue[index+1]` nem `queue[index+2]`.

O passo 3 é o que faz a fila reagir em vez de só encolher. O passo 4 é o que impede o efeito
colateral clássico de fila adaptativa: a faixa que está na tela mudar sozinha.

## O que não fazer

- **Não** reescrever a fila inteira a cada skip: o usuário vê o Up Next mudar e perde a
  confiança no app.
- **Não** criar sessão por tempo de relógio: pausa de almoço não é sessão nova. Sessão termina
  por inatividade longa (proposta: 30 min sem reprodução) ou por escolha explícita.
- **Não** guardar sessão em disco além do necessário: o estado de sessão é volátil; o que
  persiste é o evento.
