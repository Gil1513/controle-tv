import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pedidoValido, quadro } from './alexa.mjs';

test('quadro de voz segue o WebSocket: binário, com máscara e tamanho certo', () => {
  const m = Buffer.from([1, 2, 3, 4]);
  assert.deepEqual([...quadro(2, Buffer.from([5, 6, 7, 8, 9]), m)], [0x82, 0x85, 1, 2, 3, 4, 4, 4, 4, 12, 8]);
  const g = quadro(2, Buffer.alloc(3200), m);
  assert.deepEqual([...g.subarray(0, 4)], [0x82, 0xfe, 0x0c, 0x80]);
  assert.equal(g.length, 3208);
});
test('recusa ação desconhecida, código e áudio malformados', () => {
  for (const [a, v] of [['shell', ''], ['constructor', ''], ['parear', '12a4'], ['parear', ''], ['parear', undefined], ['audio', ''], ['audio', '"x"'], ['audio', 'A'.repeat(12001)]]) assert.equal(pedidoValido(a, v), false, a);
  for (const [a, v] of [['parear', '1234'], ['audio', 'AAAA'], ['inicio', ''], ['fim', undefined]]) assert.equal(pedidoValido(a, v), true, a);
});
