import { test } from 'node:test';
import assert from 'node:assert/strict';
import { comando } from './fire.mjs';

test('teclas conhecidas viram códigos fixos', () => {
  assert.equal(comando('key', 'CursorUp'), '_k 103 19');
  assert.equal(comando('key', 'Confirm'), '_k 96 23');
  assert.equal(comando('mirror'), '_m');
});
test('recusa tecla, ação e propriedades herdadas desconhecidas', () => {
  for (const [a, v] of [['key', 'reboot'], ['key', 'constructor'], ['shell', 'ls'], ['alexa', 'down'], ['text', ''], ['text', '€€']]) assert.equal(comando(a, v), null, `${a} ${v}`);
});
test('texto vira somente nomes de tecla, sem chance de injeção', () => {
  const c = comando('text', "Mônica'; rm -rf / $(id)");
  const teclas = [...c.matchAll(/DispatchPress\((KEYCODE_\w+)\)/g)].map(m => m[1].slice(8)).join(' ');
  assert.equal(teclas, 'M O N I C A SPACE R M SPACE MINUS R F SPACE SLASH SPACE I D');
  assert.ok(!c.includes('rm -rf') && !c.includes('$(id)'));
});
test('texto é limitado a 100 letras', () => {
  assert.equal([...comando('text', 'a'.repeat(500)).matchAll(/KEYCODE_A/g)].length, 100);
});
test('nome de perfil vai entre aspas e não vira comando', () => {
  assert.equal(comando('profile', 'Ana'), "_e 'Ana'");
  assert.equal(comando('profile', "D'Ávila; reboot $(id)"), "_e 'D'\\''Ávila; reboot $(id)'");
  for (const v of ['', 'a\nreboot', 'a'.repeat(81), undefined]) assert.equal(comando('profile', v), null);
});
test('só abre aplicativo com endereço bem formado', () => {
  assert.equal(comando('open', 'com.netflix.ninja/.MainActivity'), "_o 'com.netflix.ninja/.MainActivity'");
  for (const v of ["a/b'; reboot", 'com.x', '-n a/b', 'a/b c', undefined]) assert.equal(comando('open', v), null);
});
