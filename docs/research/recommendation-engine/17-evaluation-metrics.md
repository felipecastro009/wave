# Métricas e avaliação

## O problema de partida

Avaliação clássica de recomendação pressupõe rótulos de relevância e impressões. O Wave tem
um usuário por instalação, nenhum rótulo explícito em escala e **zero impressões registradas**.
Das métricas listadas no prompt original, a maioria é inaplicável aqui — não por falta de
ambição, mas por falta de dado:

| métrica | dá para medir hoje? | por quê |
|---|---|---|
| Precision@K, Recall@K | não | exige saber o que era relevante e não foi servido |
| NDCG@K, MAP, MRR | não | exige ranking ideal de referência |
| Hit Rate@K | não | exige impressão + escolha |
| CTR / taxa de aceitação | **não** | não há impressão registrada (L1) |
| Catalog/Artist Coverage | sim | sobre a fila gerada, não sobre o efeito |
| Intra-List Diversity | sim | calculável da fila |
| Repetition Rate, Artist Repetition Rate | sim | calculável da fila |
| Early Skip Rate | sim | `play_events.skippedEarly` |
| Completion Rate | sim | `play_events.completionRatio` |
| Replay Rate | sim | `play_events.repeated` (com a limitação H11) |
| Save Rate / Playlist Addition Rate | sim, após instrumentar | favoritos existem, playlist existe; falta ligar ao motor |
| Session Continuation Rate | sim, após instrumentar | precisa de `sessionId` |
| Novelty, Serendipity, Calibration | parcialmente | novidade sim; serendipidade exige rótulo de "conhecido" |
| Recommendation Latency | sim | tempo entre pedido e fila pronta |
| Playback Failure Rate | sim | métricas do player já existem |

## Conjunto mínimo proposto: cinco métricas

Escolhi cinco porque uma métrica que ninguém olha é pior que nenhuma. Todas são calculáveis a
partir de `play_events` e da fila gerada, sem impressão e sem servidor.

| # | métrica | definição operacional | o que decide |
|---|---|---|---|
| M1 | **Taxa de skip cedo** | `skippedEarly / eventos`, por superfície | se a recomendação está errada |
| M2 | **Taxa de conclusão** | `completionRatio ≥ 0,80 / eventos` | se a recomendação é boa |
| M3 | **Repetição de artista na fila** | maior fração de um artista nas 20 primeiras posições | se a diversidade está saudável |
| M4 | **Taxa de novidade aceita** | faixas nunca ouvidas com conclusão ≥ 0,80 / faixas nunca ouvidas **iniciadas** | se a exploração vale a pena |
| M5 | **Latência de geração** | p50/p95 até a fila ficar pronta | se o motor cabe no orçamento |

M1 e M2 juntas evitam o erro clássico de otimizar uma só: uma fila de sucessos antigos tem M1
baixo e M4 zero.

**Contrato que precisa estar escrito antes de implementar** — a primeira versão deixava ambíguo:

| conceito | definição |
|---|---|
| gerado | entrou na fila produzida pelo motor |
| exibido | ficou visível ao usuário (impressão) |
| iniciado | passou de 1 s tocando (hoje: existência de `play_event`) |
| concluído | `completionRatio ≥ 0,80` |
| rejeitado | skip cedo **com** `endReason = USER_SKIP` |

M4 usa iniciado no denominador e concluído no numerador — não "não pulou", que é o que o simulador
faz e é mais generoso que a definição. M1 usa exibido quando a impressão existir; antes disso, usa
iniciado, e o documento diz qual dos dois foi usado em cada número.

### Métricas auxiliares por superfície

O motor é um, as superfícies são cinco, e elas querem coisas diferentes. Comparar o skip do
autoplay com o do rádio é comparar contextos diferentes. Toda métrica deve ser lida **por
superfície**, o que exige o campo `surface` proposto em
[04](04-behavioral-signals.md#3-taxonomia-proposta).

## Avaliação offline honesta: previsão temporal

O único teste offline defensável com um usuário:

1. ordenar o histórico por tempo;
2. usar os primeiros 70 % como perfil;
3. esconder os 30 % finais;
4. pedir ao ranqueador que ordene, para cada "semente" dos 30 % finais, um pool de candidatos
   que contenha a faixa real;
5. medir em que posição a faixa real cai (MRR), e quantas das 10 primeiras posições são faixas
   que de fato apareceram nos 30 % finais (Hit@10 por construção, não por rótulo).

Isso mede **previsibilidade do seu consumo passado**, não qualidade. Serve para detectar
regressão entre versões do ranqueador com o mesmo pool; não serve para afirmar melhoria.

### Armadilhas que invalidam a comparação

- **vazamento temporal**: usar eventos posteriores ao alvo no perfil;
- **pool desigual**: comparar dois ranqueadores com listas de candidatos diferentes — foi
  exatamente o erro que cometi na primeira versão do experimento e corrigi com pools pareados
  ([16](16-experiments-and-benchmarks.md#e1e3--comparação-de-ranqueadores-com-ablação));
- **laço de feedback**: o histórico contém recomendações que o próprio motor fez; medir
  previsibilidade nesse histórico premia quem repete. Mitigação: marcar `playOrigin` e rodar a
  avaliação só sobre escolhas manuais;
- **ausência ≠ rejeição**: uma faixa não tocada não é uma faixa rejeitada.

## Shadow mode: o que ele pode e não pode provar

Desenho: o motor novo gera uma fila em paralelo, grava as escolhas em uma tabela local e **não**
altera a reprodução. Compara-se a fila sombra com a fila real.

| pergunta | shadow mode responde? |
|---|---|
| a fila nova é mais diversa? | sim |
| a fila nova repete menos? | sim |
| a fila nova é mais nova/mais familiar? | sim |
| a fila nova teria sido aceita? | **não** |
| a fila nova melhora a experiência? | **não** |

Shadow mode compara **propriedades da lista**, não reação humana. É útil como teste de sanidade
e para detectar divergência grosseira antes de expor; não substitui exposição real.

## Teste A/B local, sem rastreador

Viável e recomendado, com regras duras:

- alternância por sessão (não por faixa), para não misturar contextos;
- o usuário sabe que está em teste, numa tela de laboratório — o Wave já tem precedente de
  área de laboratório privada (`RC_PRIVATE`, `QA_AUDIT`);
- resultado fica no aparelho; exportação só manual e explícita, como já acontece com o JSON de
  perfil;
- nenhum identificador de usuário sai do aparelho.

Com um usuário, o A/B tem poder estatístico baixo: para detectar uma diferença de 5 pp na taxa
de skip com 80 % de poder seriam necessárias centenas de eventos por braço. É viável no uso
diário de Felipe, inviável para afirmar efeito em usuários que ele não observa.

## Critério de aceite para qualquer mudança do motor

Uma mudança só entra se:

1. M1 e M2 não piorarem mais de 2 pp no mesmo conjunto de eventos (mesmo pool);
2. M5 (p95 de geração) ficar abaixo do orçamento definido em
   [15](15-performance-and-privacy.md);
3. passar por duas rodadas de revisão nos mesmos binários, conforme o ciclo de engenharia do
   projeto;
4. tiver comportamento definido para as quatro situações de borda: perfil vazio, sessão
   privada, modo offline e troca de conta.

O item 1 é o mais importante e o mais fácil de esquecer: **toda métrica precisa de uma
baseline medida antes**, na mesma árvore, não em uma versão lembrada.
