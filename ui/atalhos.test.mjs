import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const html = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
const { lerApps, lerPerfis, nomeEmUso } = new Function(/\/\* atalhos:inicio \*\/([\s\S]*?)\/\* atalhos:fim \*\//.exec(html)[1] + '; return { lerApps, lerPerfis, nomeEmUso };')();

test('junta aplicativos sem repetir e deixa de fora as telas do sistema', () => {
  const r = lerApps('#LEANBACK_LAUNCHER\r\n    com.netflix.ninja/.MainActivity\r\n    com.x.filmes/.A\n#LAUNCHER\n    com.netflix.ninja/.MainActivity\n    com.amazon.ssm/.ControlPanel\n    com.y.canais/.B\n#3\npackage:com.y.canais\npackage:com.netflix.ninja\n');
  assert.deepEqual(r, [{ nome: 'Canais', abrir: 'com.y.canais/.B' }, { nome: 'Filmes', abrir: 'com.x.filmes/.A' }, { nome: 'Netflix', abrir: 'com.netflix.ninja/.MainActivity' }]);
});
test('lê os perfis e qual está em uso', () => {
  assert.deepEqual(lerPerfis('AAna, seletor de perfil\r\nPAna Maria\r\nPAna\r\n'), { nomes: ['Ana Maria', 'Ana'], atual: 'Ana' });
  assert.deepEqual(lerPerfis(''), { nomes: [], atual: '' });
});
test('nome em uso não confunde perfis de nome parecido', () => {
  assert.equal(nomeEmUso('Ana Maria, seletor', ['Ana', 'Ana Maria']), 'Ana Maria');
  assert.equal(nomeEmUso('Novo, seletor', ['Ana']), 'Novo');
});
