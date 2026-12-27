# Motor de recomendação do Wave — Fase 0

Investigação de arquitetura, viabilidade e desenho para a personalização musical do Wave.
Realizada sobre o commit `7aa5657` (branch `feat/curtidas-offline`), dezembro de 2026.

**Esta fase não alterou o app.** Nenhum arquivo de produção, gradle, release ou CI foi tocado.
Os únicos artefatos são documentos e um experimento reproduzível.

## Resposta curta

O Wave tem um motor de recomendação de **qualidade média, com quatro defeitos estruturais**:
um perfil que pode chegar vazio na chamada que mais precisa dele, quatro políticas de
recomendação concorrentes em vez de uma, nenhuma memória de sessão, e um evento que não sabe
distinguir "não gostei" de "a rede caiu".

A boa notícia é que as correções de maior impacto são as mais baratas — duas cabem em horas. O
experimento mede o custo do defeito principal: rádio aberto a frio erra 3× mais. E a ablação
**refuta** a hipótese de que memória de sessão seja a melhoria mais valiosa: o que move o
resultado é a definição de novidade
([16 §E3](16-experiments-and-benchmarks.md#e3--ablação-quem-realmente-muda-o-resultado)).

**Back-end não se justifica.** Tudo o que traz ganho medido é local por natureza, e o que só
um servidor faz — recomendação entre pessoas — exige coletar histórico individual, que é
exatamente o que o app promete não fazer. A decisão está argumentada em
[14 §9](14-proposed-architecture.md#9-app-ou-back-end--a-decisão), com as condições que a
mudariam.

## Como ler

| documento | o que responde |
|---|---|
| [00-executive-summary.md](00-executive-summary.md) | o parecer completo, com as 20 perguntas respondidas |
| [01-current-architecture.md](01-current-architecture.md) | como o motor funciona hoje, com arquivo:linha |
| [02-code-audit.md](02-code-audit.md) | achados por gravidade e o que está bem feito |
| [03-bugs-and-limitations.md](03-bugs-and-limitations.md) | as 15 hipóteses, uma por uma, com veredito |
| [04-behavioral-signals.md](04-behavioral-signals.md) | o que já coletamos, o que se perde, o que falta |
| [05-state-of-the-art.md](05-state-of-the-art.md) | o que funciona em recomendação musical, com fontes |
| [06-competitor-benchmark.md](06-competitor-benchmark.md) | os clientes open source, verificados um a um |
| [07-data-sources-and-apis.md](07-data-sources-and-apis.md) | quais APIs e datasets existem de verdade |
| [08-youtube-music-capabilities.md](08-youtube-music-capabilities.md) | o que o YTM já nos manda e o parser joga fora |
| [09-session-recommendation.md](09-session-recommendation.md) | o desenho de perfis em camadas |
| [10-music-graph.md](10-music-graph.md) | por que não um grafo, e qual tabela resolve |
| [11-adaptive-learning.md](11-adaptive-learning.md) | por que bandit não agora, e o que fazer antes |
| [12-audio-embeddings.md](12-audio-embeddings.md) | modelos, licenças e o que cabe num celular |
| [13-music-identity.md](13-music-identity.md) | a mesma gravação em cinco uploads |
| [14-proposed-architecture.md](14-proposed-architecture.md) | **a arquitetura proposta e a decisão app vs back-end** |
| [15-performance-and-privacy.md](15-performance-and-privacy.md) | orçamentos, medições e o que não pode regredir |
| [16-experiments-and-benchmarks.md](16-experiments-and-benchmarks.md) | **o experimento executado**, com números |
| [17-evaluation-metrics.md](17-evaluation-metrics.md) | como medir se melhorou, com um usuário só |
| [18-infrastructure-and-costs.md](18-infrastructure-and-costs.md) | custos reais dos três cenários |
| [19-feasibility-matrix.md](19-feasibility-matrix.md) | 32 iniciativas classificadas |
| [20-implementation-roadmap.md](20-implementation-roadmap.md) | seis fases, com critério de aceite e rollback |
| [21-open-questions.md](21-open-questions.md) | o que não foi possível decidir, e como fechar |
| [22-references.md](22-references.md) | fontes, com data de verificação |

Experimento: [`experiments/ranker_sim.py`](experiments/ranker_sim.py) — porte fiel do
ranqueador para Python, sem dependências além da biblioteca padrão. Roda em 4 segundos.

```
python3 docs/research/recommendation-engine/experiments/ranker_sim.py \
  --seed 7 --days 90 --out /tmp/results.json
```

## Convenções deste conjunto

- **Medido** = produzido por código executado nesta investigação.
- **Estimado** = conta declarada, com a fórmula à mostra.
- **Suposição** = premissa assumida, não verificada.
- Toda afirmação sobre o Wave tem `arquivo:linha`. Toda afirmação sobre terceiros tem URL.
- Nada aqui foi validado em aparelho físico. O que exige execução está marcado `NOT_RUN` em
  [16 §E5](16-experiments-and-benchmarks.md#e5--protocolos-que-exigem-aparelho-não-executados).

## Limites desta fase

1. Nenhuma execução no aparelho. Todas as conclusões sobre comportamento em campo são estáticas
   ou de simulação.
2. Nenhum dado de uso real. O experimento usa um ouvinte sintético com preferência declarada.
3. O motor recomendador é de um usuário por instalação; nada aqui sobre satisfação de terceiros.
4. A revisão independente por outro provedor **foi** feita antes da entrega (Codex/GPT-6.3 Astra,
   esforço médio). Vinte apontamentos; os que sobreviveram à verificação no código reescreveram
   cinco pontos do plano, registrados em
   [00 §Revisão independente](00-executive-summary.md#revisão-independente).
