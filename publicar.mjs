// Publica no GitHub a versão que está em android/AndroidManifest.xml: testa, gera o APK e cria a release.
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
const run = (c, ...a) => execFileSync(c, a, { stdio: 'inherit', cwd: import.meta.dirname });
const ler = (c, ...a) => execFileSync(c, a, { encoding: 'utf8', cwd: import.meta.dirname }).trim();

const versao = /versionName="([\d.]+)"/.exec(readFileSync(new URL('android/AndroidManifest.xml', import.meta.url), 'utf8'))[1];
const tag = `v${versao}`;
if (ler('git', 'status', '--porcelain')) throw new Error('Há mudanças sem commit. Faça o commit antes de publicar.');
if (ler('git', 'ls-remote', '--tags', 'origin', tag)) throw new Error(`${tag} já foi publicada. Aumente versionCode e versionName no AndroidManifest.xml.`);
run('node', '--test', 'pc/fire.test.mjs', 'pc/alexa.test.mjs', 'pc/server.test.mjs', 'ui/versao.test.mjs', 'ui/fala.test.mjs', 'ui/atalhos.test.mjs');
run('node', 'android/build.mjs');
run('git', 'push', 'origin', 'HEAD');
run('gh', 'release', 'create', tag, 'controle-tv.apk', '--title', `Controle da TV ${versao}`, '--generate-notes', '--target', ler('git', 'rev-parse', 'HEAD'));
