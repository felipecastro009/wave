# Experimentos e benchmarks

## Regra de leitura

Nesta seção, **medido** significa: número produzido por código executado nesta investigação.
**Estimado** significa: conta feita à mão, com a fórmula à mostra. **Suposição** significa:
premissa declarada, não verificada.

Nenhum número aqui prova que o Wave vai agradar mais pessoas. O experimento mede
**propriedades do ranqueador** sob um ouvinte sintético com preferência conhecida. Alegação de
satisfação real exige gente real e está fora de alcance nesta fase.

## E1..E3 — Comparação de ranqueadores, com ablação

### Artefatos

- Código: `docs/research/recommendation-engine/experiments/ranker_sim.py` (Python 3.9, só stdlib)
- Saída bruta: diretório privado do projeto, `evidence/2026-12-27-recommendation-research/`
- Comando:

```
python3 docs/research/recommendation-engine/experiments/ranker_sim.py \
  --seed 7 --days 90 \
  --out <diretório-privado>/results-seed7.json
```

39 execuções (7 configurações estáveis × 3 sementes + 6 configurações de deriva × 3 sementes).
Tempo medido: ~4 s.

### O que é fiel ao app e o que é modelo

Fiel, linha a linha: `UserTasteProfile.compute` (decaimento duplo 7/180 d, peso por evento,
boost de contexto, corte em 25 artistas e 40 faixas) e
`UserTasteProfile.rankCandidates` + `DiversityEngine.selectBatch` (score familiaridade/novidade,
identidade de faixa, cooldown de artista 4, fallback de artista mais antigo). O relógio é fixo
(`NOW_MS`), porque o decaimento depende do tempo e o relógio real tornava a rodada irreprodutível.

Modelado, não fiel: a fonte de candidatos (o `related` do YTM é substituído por uma vizinhança
sintética de artistas do mesmo gênero, com 40 % de contaminação de outro gênero); o ouvinte
(utilidade latente = afinidade de gênero + qualidade da faixa − saturação recente); o catálogo
(300 artistas × 10 faixas, 5 gêneros, **sem uploads alternativos** — por isso a identidade de
gravação degenera em identidade de id e o porte é equivalente nesse ponto).

**Limitação que muda a leitura**: no mundo de gosto estável, explorar não tem como dar certo —
não existe nada de bom que o ouvinte ainda não conheça. Esse mundo mede o **custo** da
exploração, nunca o benefício.

### E1 — Custo do perfil vazio

| ranqueador | skip cedo | conclusão | novidade servida |
|---|---|---|---|
| perfil real (atual) | **7,6 %** | **89,9 %** | 21,2 % |
| perfil vazio (o bug A1) | **23,3 %** | **72,9 %** | 35,8 % |

Média de 3 sementes, 96 faixas servidas por execução, mesmo pool de candidatos e mesmos
sorteios nas duas variantes (comparação pareada).

**Leitura**: o rádio aberto a frio erra ~3× mais e conclui 17 pontos percentuais menos. É o
defeito de maior custo por linha de código corrigida de toda a auditoria, e o único ganho
**inequívoco** do experimento.

### E2 — Perfil de artista e de faixa: os cortes são pequenos demais

| métrica | medido |
|---|---|
| faixas bem ouvidas no histórico (conclusão ≥ 50 %) | 1.178 |
| faixas visíveis para a checagem de novidade | 40 |
| faixas bem ouvidas **fora** dessa janela | 1.138 (**96,6 %**) |
| artistas ouvidos | 299 |
| artistas visíveis para a familiaridade | 25 (**8,4 %**) |

### E3 — Ablação: quem realmente muda o resultado

Cada linha liga **uma** mudança sobre o ranqueador atual. É a tabela que corrige a primeira versão
deste documento, que atribuía à sessão um ganho que era de outra coisa.

**Gosto estável (12 rodadas, nenhuma mudança de preferência):**

| variante | skip | conclusão | novidade servida |
|---|---|---|---|
| atual | 7,6 % | 89,9 % | 21,2 % |
| + perfil de sessão (`session_only`) | **6,3 %** | **91,3 %** | 21,2 % |
| + bloqueio de rejeições (`rejects_only`) | 7,6 % | 89,9 % | 21,2 % |
| novidade sobre todo o histórico (`novelty_full`) | 29,5 % | 64,9 % | 55,9 % |
| pacote completo (`bundle`) | 45,1 % | 44,8 % | 82,3 % |
| pacote sem sessão (`bundle_no_session`) | 29,5 % | 64,9 % | 55,9 % |

**Gosto que muda na rodada 6 de 12:**

| variante | skip antes | skip depois | skip total |
|---|---|---|---|
| atual | 0,0 % | 55,6 % | 27,8 % |
| + perfil de sessão | 1,4 % | 58,3 % | 29,9 % |
| novidade sobre todo o histórico | 18,1 % | **37,5 %** | 27,8 % |
| pacote sem sessão | 18,1 % | 37,5 % | 27,8 % |
| pacote completo | 38,2 % | **21,5 %** | 29,9 % |
| perfil vazio | 19,4 % | 43,1 % | 31,2 % |

### O que a ablação mostra — e desmente a versão anterior deste documento

1. **O perfil de sessão isolado não conserta a deriva.** Ele melhora o cenário estável em 1,3 pp
   e piora o cenário de deriva em 2,7 pp. A explicação é direta: no instante em que o gosto vira,
   os últimos 20 eventos ainda são do gosto antigo — a sessão chega atrasada.
2. **O que move o resultado pós-deriva é a definição de novidade**, não a sessão: `novelty_full`
   leva o skip pós-mudança de 55,6 % para 37,5 %.
3. **O pacote que eu propus era uma combinação ruim.** O custo de 45 % de skip no cenário estável
   vem inteiro de `novelty_full` (a variante sem sessão tem exatamente os mesmos 29,5 %), e a
   sessão, dentro do pacote, adiciona mais 15,6 pp de custo no cenário estável em troca de 16 pp
   de ganho na deriva. Ou seja: os componentes **não são aditivos**, e a atribuição da primeira
   versão estava errada.
4. **No agregado de 50/50 entre as duas fases, o pacote é pior que o atual**: 29,9 % contra
   27,8 %.

**Consequência para o plano**: a memória de sessão deixa de ser "a melhoria mais valiosa
disponível" e passa a ser **uma mudança de baixo risco e ganho não demonstrado**. O único ganho
medido e inequívoco continua sendo corrigir o perfil vazio. A hipótese de que a sessão é o que
importa **não foi confirmada** — foi refutada na forma em que eu a havia enunciado.

### O que o experimento NÃO consegue dizer

1. Nada sobre satisfação real: utilidade sintética não é gosto humano.
2. Nada sobre a fonte de candidatos real. O `related` do YTM tem estrutura que a vizinhança
   sintética não reproduz — em especial, reflete coocorrência de bilhões de sessões.
3. Nada sobre H13 (deriva do autoplay) isoladamente: para testá-la o pool de candidatos precisaria
   reagir à semente, e o modelo sintético não faz isso de forma crível.
4. O mundo não tem uploads alternativos, então a chave de gravação não é exercitada.
5. A deriva é abrupta e binária; gosto real muda em rampa, com recaídas.
6. Não há viés de posição: o ouvinte sintético avalia a faixa, não a posição na fila.

## E5 — Protocolos que exigem aparelho (não executados)

Registrados para que a próxima fase possa reproduzir, e para que ninguém confunda ausência de
teste com aprovação.

| # | pergunta | protocolo | evidência a coletar |
|---|---|---|---|
| P1 | A1 acontece em campo? | instalar release, abrir direto pelo atalho de rádio sem abrir Estatísticas; capturar `startSmartRadio` com log do tamanho de `insights.topArtists` | log com 0 vs >0 artistas |
| P2 | H8 contamina o perfil? | simular falha de rede no meio de uma faixa (modo avião entre 1 s e 30 s); inspecionar `play_events.skippedEarly` | linha gravada com `skippedEarly = 1` e `endReason` ausente |
| P3 | Autoplay se afasta do início? | sessão de 90 min deixando o autoplay trabalhar; registrar gênero/artista a cada 8 faixas | desvio de distribuição vs primeiras 8 |
| P4 | Custo do perfil | `Macrobenchmark` ou trace de `UserTasteProfile.compute` com 10 000 eventos | tempo de CPU e alocação |
| P5 | H6 em campo | selecionar "Semana" em Estatísticas, voltar, iniciar rádio | ordem da fila com e sem o filtro |

Nenhum desses cinco rodou. Estado: **NOT_RUN**.

## Benchmarks de terceiros

Não reproduzi nenhum benchmark externo. Quando este documento cita resultado de terceiro, ele
está referenciado em [22-references.md](22-references.md) e diz explicitamente que é citação,
não medição local.
