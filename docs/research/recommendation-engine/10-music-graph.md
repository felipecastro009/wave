# Grafo musical local

## Veredito

**Não construa um grafo. Construa duas tabelas.**

O que o prompt original chama de "grafo musical" é, na prática, uma pergunta: *dado o que estou
ouvindo agora, o que costuma vir junto?* Com um único usuário, essa pergunta é respondida por
contagem de coocorrência em SQL. `PageRank`, `random walk with restart`, embeddings de grafo e
banco de grafos dedicado resolvem problemas de escala e esparsidade que o Wave não tem — e
trazem complexidade operacional que ele teria de carregar para sempre.

## A conta

Premissas declaradas: 10 000 eventos retidos (`LocalLibrary.kt:179`), janela de sessão de 20
eventos, pares gerados apenas dentro da janela.

- pares por sessão: `20 × 19 / 2 = 190` se a janela fosse tratada como completa;
- na prática, para cada evento, os 5 anteriores: `5 × 10 000 = 50 000` pares brutos;
- arestas distintas após deduplicação: **estimativa de 20 000 a 40 000** (pares repetidos
  colapsam; o histórico é concentrado);
- por aresta (dois `TEXT` de 24 bytes + `INT` de contagem + índice): ~120 bytes;
- **total estimado: 2,4 a 4,8 MB**, com índice.

Isso é ruído no armazenamento de um app que já guarda áudio baixado. O problema nunca foi
espaço.

## O que um grafo dedicado adicionaria

| capacidade | precisa de grafo dedicado? | alternativa SQL |
|---|---|---|
| "toca junto com" | não | contagem de pares |
| "depois de X, Y" (direcional) | não | par ordenado com contagem |
| similaridade normalizada (PMI/PPMI) | não | cálculo na leitura |
| vizinhos de segunda ordem ("amigos dos amigos") | não | um `JOIN` a mais |
| PageRank personalizado | tecnicamente sim, praticamente não | ver abaixo |
| milhões de nós, consulta por caminho | sim | fora de escopo |

**PageRank personalizado**: o custo é `O(iterações × arestas)`. Com 40 000 arestas e 10
iterações, 400 000 operações por consulta — viável, mas o resultado para um grafo de um usuário
é dominado pelo prior (as sementes), porque o grafo é ralo e local. O ganho sobre "top-K
vizinhos por PPMI" não foi demonstrado em nenhum lugar para este regime, e não vou inventar
que foi.

Decisão: **PPMI + top-K vizinhos**, sem propagação.

## Schema concreto

```sql
CREATE TABLE track_pair (
  a_key TEXT NOT NULL,          -- recordingKey normalizado
  b_key TEXT NOT NULL,
  together INTEGER NOT NULL DEFAULT 0,   -- mesma janela de sessão
  after INTEGER NOT NULL DEFAULT 0,      -- b veio depois de a
  last_seen_ms INTEGER NOT NULL,
  PRIMARY KEY (a_key, b_key)
);

CREATE TABLE artist_pair (
  a_key TEXT NOT NULL,
  b_key TEXT NOT NULL,
  together INTEGER NOT NULL DEFAULT 0,
  last_seen_ms INTEGER NOT NULL,
  PRIMARY KEY (a_key, b_key)
);
```

Nada de tabela de arestas genérica com tipo de relação. As relações que importam são duas, e
cada uma tem uma consulta que a usa. "Pertence à mesma playlist" já está em
`playlist_entries`; "compartilha artista" é `artistKey`; "compartilha gênero" não existe no
dado local (o YTM não devolve gênero por faixa no `related`).

### Escrita

Uma linha por par novo, não uma varredura da janela. O evento que chegou é cruzado com os cinco
anteriores — `O(5)` por evento, e cada par é contado uma vez por ocorrência, que é o que se quer
numa contagem de coocorrência.

```kotlin
/** Uma escrita por evento concluído: cruza o evento novo com os cinco anteriores. */
suspend fun recordCooccurrence(previous: List<PlayEventRow>, current: PlayEventRow) {
    for (prior in previous.takeLast(5)) {
        upsertPair(prior.recordingKey, current.recordingKey, together = 1, after = 1, now = clock())
    }
}
```

A versão anterior deste documento percorria todas as combinações dos seis últimos eventos e dizia
"5 upserts" — as duas coisas não fecham: a janela completa dá 15 pares por evento, e pares antigos
voltam a ser contados a cada entrada nova, o que infla a aresta sem que nada novo tenha acontecido.

### Leitura

```sql
SELECT b_key,
       SUM(together) AS together,
       SUM(after)    AS after
FROM track_pair
WHERE a_key IN (:sessionKeys) AND a_key != b_key
GROUP BY b_key
ORDER BY SUM(together + 2 * after) DESC
LIMIT 40;
```

Agregar explicitamente, e não devolver colunas nuas junto de `GROUP BY` — o SQLite aceita e escolhe
uma linha arbitrária, o que produz um número silenciosamente errado.

## Equivalência entre incremental e reconstrução

A tabela é derivada: reconstruir de `play_events` tem de produzir o mesmo resultado que aplicar os
eventos um a um. Sem esse teste, a poda e a reconstrução divergem em silêncio e o "toca junto"
passa a depender de quando o banco foi limpo. Vale um teste que:

1. aplica N eventos incrementalmente;
2. reconstrói do zero a partir dos mesmos N eventos;
3. compara as arestas e os pesos.

## PPMI: quando vale complicar

A contagem bruta favorece faixas onipresentes. PPMI corrige:

```
pmi(a,b) = log( P(a,b) / (P(a) · P(b)) )
ppmi     = max(0, pmi)
```

Com 40 000 arestas, o cálculo é trivial, mas **só vale depois que houver dados suficientes para
as probabilidades marginais significarem algo**. Antes de ~2 000 eventos, a contagem bruta é
melhor: PPMI sobre amostra pequena amplifica ruído.

Regra de bolso declarada: contagem bruta até 2 000 eventos; PPMI acima disso.

## Crescimento e poda

- **Limite por nó**: manter no máximo 50 vizinhos por `a_key`. Acima disso, uma faixa popular
  vira hub e degrada todo o resto. Poda na escrita, não em job noturno.
- **Esquecimento**: peso decrescente por `last_seen_ms` (meia-vida de 180 dias, igual ao perfil
  longo). Aresta com contagem ponderada < 1 é apagada.
- **Teto de linhas**: `DELETE` das arestas de menor peso ponderado quando passar de 60 000.
- **Reconstrução**: derivada de `play_events`; apagar tudo e recalcular é sempre possível. Isso
  é o que permite tratá-lo como cache e não como fonte de verdade.

## O que o grafo resolveria que o perfil não resolve

Um caso concreto e real: você ouve MPB e rock, e uma sessão começa em **Djavan**. O perfil de
artista diz "Djavan é forte". O grafo de coocorrência diz "depois de Djavan, no *seu* histórico,
vem Ivan Lins e não Chico Buarque, embora ambos sejam mais fortes no perfil". Isso é
informação que só a sequência tem, e é exatamente o tipo de coisa que o `related` do YTM não
sabe sobre **você**.

É esse o ganho. Ele é modesto, é real, e não exige nada além de duas tabelas.

## O que não fazer

- **Não** usar Room com uma entidade de aresta genérica e consultas recursivas: SQLite faz
  recursão com CTE desde 3.8.3, mas consulta recursiva sobre 40 000 arestas em aparelho de
  entrada não é onde se ganha desempenho.
- **Não** introduzir biblioteca de grafo. Uma dependência nova num app que já precisa de
  desugaring, Android Auto e minSdk 26 tem custo de manutenção maior que o problema.
- **Não** construir o grafo antes de corrigir o evento (`endReason`, `origin`, `sessionId`). Um
  grafo alimentado por skips que na verdade foram falhas de rede aprende a coisa errada com
  mais eficiência ainda.
