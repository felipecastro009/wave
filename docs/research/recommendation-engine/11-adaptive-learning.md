# Aprendizado adaptativo e bandits

## Veredito

**Bandit agora é a resposta errada.** Não por ser difícil, mas porque falta o dado que o
algoritmo precisa para aprender: **impressão**. Sem saber o que foi mostrado e não escolhido,
um bandit aprende só com o que ele mesmo escolheu — que é a definição de viés de seleção.

O caminho correto é: instrumentar → medir → só então adaptar. E há uma exceção que vale já:
o **peso de sessão** pode ser adaptado com uma regra simples, sem bandit.

## O que um bandit precisa e o que o Wave tem

| requisito | Wave hoje |
|---|---|
| braço (o que se escolhe) | existe: estratégia, fonte, faixa |
| recompensa | parcial: conclusão, skip, replay, favorito |
| **contexto** | parcial: hora, sessão |
| **observação de braços não escolhidos** | **não existe** |
| volume de eventos por braço | baixo (um usuário) |

O quarto item é o que mata. "Não escolhi" não está gravado em lugar nenhum (L1 em
[03](03-bugs-and-limitations.md)). Sem ele, `Thompson sampling` degenera: o braço nunca puxado
mantém o prior, mas como não há contrapeso observado, a política converge para o primeiro braço
que funcionou e nunca reavalia — convergência prematura com aparência de aprendizado.

## Escolha do braço: estratégia, não faixa

Se for para usar bandit, o braço certo é a **estratégia que gerou o candidato**, com 5 braços:

| braço | candidatos |
|---|---|
| `FAMILIAR` | perfil longo, alta afinidade |
| `DESCOBERTA` | artistas relacionados, nunca ouvidos |
| `NOSTALGIA` | ouvidos forte, não tocados em 60+ dias |
| `CONTINUIDADE` | coocorrência com a sessão atual |
| `LANÇAMENTO` | novidades de artistas do perfil |

Braço por faixa individual é inviável: milhares de braços, um evento cada, nenhuma
convergência possível com um usuário. Braço por fonte de candidato é possível, mas a fonte é
quase constante (YTM domina), então não há o que aprender.

### Uma formulação honesta para 5 braços

Thompson com prior Beta(1,1) por braço, recompensa binária "a faixa foi concluída":

- amostrar `θ_i ~ Beta(α_i, β_i)` por braço;
- escolher `argmax θ_i`;
- atualizar `α/β` com o resultado observado.

Quantidade de eventos para algo significativo: com 5 braços e recompensa binária, para
distinguir dois braços com taxas 0,70 e 0,55 com 80 % de poder, são ~150 amostras por braço —
750 eventos. Num uso diário de ~50 faixas, isso é **duas semanas** por superfície, sem contar
a meia-vida do gosto (7 dias), que faz o alvo se mover mais rápido do que a medição. Esse é o
argumento decisivo contra bandit de recompensa binária aqui: o sistema aprende mais devagar do
que o mundo muda.

## O que fazer em vez disso

### Fase 1 — regra de sessão (sem aprendizado)

O experimento E4 mostrou que o ganho está em **ter** perfil de sessão, não em aprendê-lo.
Comece com peso fixo: `0,35` de sessão, `0,65` de longo. Simples, explicável, reversível.

### Fase 2 — adaptação de um parâmetro só

Quando houver ~2 semanas de eventos com `endReason`:

```
peso_sessão ← clip(peso_sessão + η · (taxa_conclusão_sessão − taxa_conclusão_longo), 0,15, 0,55)
η = 0,02
```

Um parâmetro, uma direção, um limite. Isso é aprendizado online de verdade, com um grau de
liberdade só — e é auditável: dá para plotar o valor ao longo do tempo e ver o que aconteceu.

### Fase 3 — bandit sobre estratégias, se e somente se

Condições obrigatórias antes: impressão registrada, `strategyId` por candidato, `playOrigin` no
evento, e pelo menos 8 semanas de dados. Se essas quatro não estiverem verdadeiras, não é
bandit que falta; é dado.

## Reward function com o que existe hoje

| sinal | valor | por quê |
|---|---|---|
| conclusão ≥ 0,80 | +1,0 | o sinal mais confiável |
| conclusão ≥ 0,80 + repetição | +1,3 | reforço explícito de preferência |
| favoritar / baixar / playlist | +1,5 | ação durável |
| skip antes de 30 s com `endReason = USER_SKIP` | −1,0 | rejeição |
| skip com `SOURCE_FAILURE` / `NETWORK_FAILURE` | **0** | não é sinal (H8) |
| próximo depois de 50 % | −0,2 | ambivalente |
| ⌀ (não tocada) | **não observado** | é aqui que falta a impressão |

A ausência do último item é a razão técnica, não moral, de o bandit não entrar agora.

## Riscos, e o que fazer com cada um

| risco | no Wave | mitigação |
|---|---|---|
| cold start | grave: uma instalação nova tem zero evento | perfil híbrido com o que o YTM já sabe; nunca bandit antes de ~200 eventos |
| feedback esparso | grave: um usuário | agregação por estratégia, não por faixa |
| position bias | existe: as primeiras faixas da fila são mais ouvidas | logar `queuePosition` e normalizar |
| exposure bias | existe: o motor só aprende sobre o que ele escolheu | impressão obrigatória |
| feedback loop | existe e é assimétrico (H14) | limitar reforço positivo repetido; decaimento já ajuda |
| recompensa atrasada | existe: favoritar pode vir dias depois | ligar favorito ao último evento da faixa, não ao instante do toque |
| esquecimento catastrófico | baixo com decaimento duplo | manter o perfil longo como âncora |
| exploração irritante | alto risco percebido | piso e teto de novidade por superfície ([14](14-proposed-architecture.md#4-políticas-por-superfície-em-vez-de-quatro-ranqueadores)) |
| convergência prematura | alto com 5 braços e poucos eventos | epsilon mínimo de 0,10 permanente |

## Custo em recursos

| item | memória | CPU | quando |
|---|---|---|---|
| regra de sessão | ~2 KB por sessão | O(20) por evento | sempre |
| adaptação de 1 parâmetro | 8 bytes | O(1) | por evento |
| bandit 5 braços | ~200 bytes | O(5) por decisão | por lote de fila |
| bandit por faixa | ~MBs (milhares de braços) | O(k) | **não recomendado** |

Nenhum desses é o gargalo. O gargalo é o dado, não a conta.

## Sofisticação de recompensa também é prematura

Modelar "descoberta bem-sucedida" ou "saturação" como recompensas compostas exige pesos que
ninguém sabe calibrar. Com um usuário, o risco de ajustar a recompensa até ela concordar com a
intuição de quem programou é alto, e o resultado é um sistema que aprende o gosto do
programador. Começar com um sinal binário e um parâmetro é mais defensável do que um reward
multidimensional sem validação.
