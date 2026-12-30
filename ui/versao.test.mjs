import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
// testa a mesma função que vai no app, extraída da página
const html = readFileSync(new URL('./index.html', import.meta.url), 'utf8');
const fonte = /\/\* versao:inicio \*\/([\s\S]*?)\/\* versao:fim \*\//.exec(html)?.[1];
const versaoNova = new Function(`${fonte}; return versaoNova;`)();
const rel = (tag, extra = {}) => ({ tag_name: tag, assets: [{ name: 'controle-tv.apk', browser_download_url: 'https://x/controle-tv.apk' }], ...extra });

test('oferece só versão maior, comparando números', () => {
  assert.deepEqual(versaoNova(rel('v1.10'), '1.9'), { versao: '1.10', url: 'https://x/controle-tv.apk' });
  assert.equal(versaoNova(rel('v2.0'), '1.9').versao, '2.0');
  assert.equal(versaoNova(rel('v1.2.1'), '1.2').versao, '1.2.1');
  for (const t of ['v1.9', 'v1.8', 'v0.99', 'v1.9.0']) assert.equal(versaoNova(rel(t), '1.9'), null, t);
});
test('ignora release sem APK ou com etiqueta estranha', () => {
  assert.equal(versaoNova({ tag_name: 'v9.0', assets: [] }, '1.0'), null);
  assert.equal(versaoNova(rel('teste'), '1.0'), null);
  assert.equal(versaoNova({ message: 'Not Found' }, '1.0'), null);
});
