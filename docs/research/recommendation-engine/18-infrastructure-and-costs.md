# Infraestrutura e custos

## Regra deste documento

Preços verificados nesta sessão, com data e fonte. Câmbio não é inventado: os valores ficam em
EUR/USD, que é a moeda em que seriam pagos. Conversão para real depende do dia e não muda a
conclusão em nenhum dos cenários.

**A conclusão antecipada, para não perder o leitor no meio**: o custo monetário de um back-end
é baixo. O que o torna caro é outra coisa — operação, obrigação de disponibilidade, guarda de
dado pessoal e o fato de que o ganho que ele traz é justamente o que o projeto não quer.

## Cenários

### Cenário A — Local primeiro (recomendado)

Nada de infraestrutura própria. Tudo o que a [14](14-proposed-architecture.md) propõe roda no
aparelho.

| item | custo mensal |
|---|---|
| servidor | €0 |
| armazenamento | €0 |
| rede | €0 (o tráfego é para o YouTube Music, como hoje) |
| operação | €0 |

Escala: linear em nada. 100 ou 100.000 usuários custam o mesmo: zero. Esse é o argumento mais
forte a favor, e não é ideológico — é que o custo marginal de um usuário é literalmente zero.

Risco aceito: cada usuário depende do próprio aparelho para a inteligência. Aparelho fraco tem
menos features, não um serviço degradado.

### Cenário B — Híbrido (processamento local + serviço opcional)

Serviço sem estado, com metadados e artefatos compartilhados: catálogo de similaridade
pré-calculada, cache de "artistas relacionados", arquivos estáticos. Nenhum dado de usuário no
servidor.

Preços verificados:

| provedor | item | preço | verificado em |
|---|---|---|---|
| Hetzner Cloud | plano "Regular Performance", entrada | €5,49/mês (excl. VAT) | 2026-12-27 |
| Hetzner Cloud | plano "General Purpose" (vCPU dedicada), entrada | €36,99/mês | 2026-12-27 |
| Cloudflare R2 | armazenamento Standard | US$ 0,0185/GB-mês (US$ 0,015 até 15/03/2027 para assinaturas antigas) | 2026-12-27 |
| Cloudflare R2 | egresso | US$ 0 | 2026-12-27 |
| Cloudflare R2 | franquia gratuita | 10 GB-mês, 1 M Class A, 10 M Class B | 2026-12-27 |

Premissas declaradas para a conta:

- 100 requisições por usuário ativo por dia (generoso: o rádio faz 1 por geração, a Home 1 por
  refresh);
- 30 dias por mês → 3 000 requisições/usuário/mês;
- uma instância de €5,49 atende com folga 2 000 usuários ativos nesse perfil de carga
  (**estimativa**, não benchmark — o serviço é cache de leitura);
- artefatos estáticos: ~2 GB (similaridade + metadados), dentro da franquia R2.

| usuários ativos | instâncias | custo/mês | custo por usuário |
|---|---|---|---|
| 100 | 1 | €5,49 | €0,055 |
| 1.000 | 1 | €5,49 | €0,0055 |
| 10.000 | 5 | €27,45 | €0,0027 |
| 100.000 | 50 (ou ~8 dedicadas) | ~€275–300 | ~€0,003 |

As duas últimas linhas são **extrapolação**, não medida: a capacidade de "2 000 usuários ativos por
instância" não foi testada, e o custo de distribuição estática (R2) tem estrutura diferente da de
um servidor dinâmico. Trate a coluna como ordem de grandeza.

O custo monetário é irrelevante em qualquer escala. O custo real é o que a tabela não mostra:

| custo escondido | magnitude |
|---|---|
| manter o serviço no ar | obrigação permanente de uma pessoa |
| corrigir incidente às 23h | não tem preço fixo |
| LGPD: mesmo sem dado pessoal, há dever de informação e segurança | jurídico |
| dependência de terceiro | o preço do Hetzner pode mudar; o serviço pode encerrar |
| quebra de promessa | "sem rastreador" vira "sem rastreador, mas com um servidor nosso" |

### Cenário C — Avançado (infraestrutura própria, dados entre usuários)

Recomendação colaborativa, treinamento central, busca vetorial, modelo de ranking neural.

Componentes e ordem de grandeza:

| componente | custo mensal estimado | base |
|---|---|---|
| banco com vetores (Postgres + pgvector) | €10–40 | instância pequena |
| servidor de aplicação | €7–37 | Hetzner verificado |
| GPU para gerar embeddings (uma vez) | US$ 10–50 no total | 1 M faixas × ~50 ms em GPU alugada; **estimativa** |
| armazenamento de embeddings | < US$ 0,10/mês | 1 M × 512 dims × 4 B ≈ 2 GB em R2 |
| engenharia e operação | a maior parcela | — |

De novo: dinheiro não é o obstáculo. Os obstáculos do cenário C são outros três, e nenhum se
resolve com orçamento:

1. **Dado**: recomendação colaborativa exige histórico individual de muitas pessoas. Coletar
   isso contradiz a premissa de privacidade do app.
2. **Licença**: embeddings de áudio derivados de streams não são redistribuíveis, e a maioria
   dos modelos é research-only ou non-commercial (ver [12](12-audio-embeddings.md)).
3. **Escala**: com uma base pequena, collaborative filtering rende menos que a heurística local.
   Com uma base grande, o projeto passaria a ter um passivo de dados pessoais.

## Serviços gerenciados: avaliação

| serviço | veredito | por quê |
|---|---|---|
| Amazon Personalize | **não** | custo por usuário treinado + dados pessoais fora do aparelho; benefício só com catálogo e população grandes |
| Serviços gerenciados de recomendação (Recombee e afins) | **não** | mesma objeção, com dependência comercial |
| Bancos vetoriais hospedados (Pinecone e afins) | **não agora** | resolve busca que o app não precisa fazer |
| Supabase | **não** | não há o que hospedar hoje |
| PostgreSQL + pgvector | **só no cenário C** | é o caminho mais barato para vetores, se algum dia existir |
| Serverless (Functions) | **não** | latência de cold start pior que a alternativa local, para zero benefício |
| VPS própria | **só no cenário B** | €5,49/mês, e ainda assim opcional |
| LLM comercial | **não como ranqueador** | latência, custo por chamada, não determinismo; continua aceitável como ferramenta de descoberta opt-in |

## A conta que importa

| | A | B | C |
|---|---|---|---|
| custo em 100 usuários | €0 | €5,49/mês | ~€60/mês |
| custo em 100.000 usuários | €0 | ~€300/mês | milhares/mês |
| dado pessoal sai do aparelho | não | não (se bem feito) | sim |
| funciona offline | sim | sim | não |
| dependência de terceiro | nenhuma | uma | várias |
| ganho incremental sobre A | — | pequeno, e não demonstrado | não demonstrado |
| risco de licença | nenhum | baixo | alto |

**Recomendação**: Cenário A. O B só entra se aparecer uma necessidade concreta que o local não
atenda, e nesse caso deve começar por R2 + arquivo estático, sem servidor de aplicação. O C não
se justifica nas condições atuais — nem por dinheiro, nem por técnica, e principalmente não por
privacidade.
