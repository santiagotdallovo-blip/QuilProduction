# Busca vetorial e RAG (`Quil.vector`)

Coleções persistentes em SQLite, similaridade do cosseno, busca exata (boa até dezenas de milhares de itens).
Os vetores vêm de um modelo de embeddings (`Quil.ai.client().embed`, transformers.js na página, etc.).

```js
const ai = Quil.ai.client({ baseUrl: 'http://127.0.0.1:8080/v1', embeddingModel: 'nomic-embed-text' });
const col = await Quil.vector.open('notas');
async function indexar(notas) {
  const vecs = await ai.embed(notas.map(n => n.texto));
  await col.addMany(notas.map((n, i) => ({ id: n.id, vector: vecs[i], meta: { texto: n.texto, pasta: n.pasta } })));
}
async function perguntar(pergunta) {
  const [q] = await ai.embed(pergunta);
  const trechos = await col.search(q, { k: 4, minScore: 0.3, filter: { pasta: 'trabalho' } });
  return ai.chat([
    { role: 'system', content: 'Responda só com base nos trechos.' },
    { role: 'user', content: trechos.map(t => '- ' + t.meta.texto).join('\n') + '\n\nPergunta: ' + pergunta }
  ]);
}
```
Vetores de dimensões diferentes não se misturam (a busca ignora outras dimensões).
