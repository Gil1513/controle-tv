import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const html = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
const fonte = /\/\* fala:inicio \*\/([\s\S]*?)\/\* fala:fim \*\//.exec(html)?.[1];
const oQueBuscar = new Function(`${fonte}; return oQueBuscar;`)();

test('tira o pedido e deixa só o que deve ser pesquisado', () => {
  for (const [fala, busca] of [
    ['Alexa, abrir Netflix', 'Netflix'], ['abra o YouTube', 'YouTube'], ['pesquisar por Turma da Mônica', 'Turma da Mônica'],
    ['quero assistir a série Ruptura', 'série Ruptura'], ['Procure filmes de ação', 'filmes de ação'], ['Stranger Things', 'Stranger Things'],
    ['O Auto da Compadecida', 'O Auto da Compadecida'], ['Alexandre e Outros Heróis', 'Alexandre e Outros Heróis'], ['Aberto até de madrugada', 'Aberto até de madrugada'],
  ]) assert.equal(oQueBuscar(fala), busca, fala);
});
test('não apaga tudo quando só há o verbo', () => assert.equal(oQueBuscar('abrir'), 'abrir'));
