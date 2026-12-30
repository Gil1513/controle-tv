// Gera controle-tv.apk usando só o SDK do Android e o JDK (sem Gradle).
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, rmSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = fileURLToPath(new URL('.', import.meta.url)), out = join(dir, 'build');
const sdk = process.env.ANDROID_HOME;
if (!sdk) throw new Error('Defina ANDROID_HOME com a pasta do Android SDK.');
const bt = join(sdk, 'build-tools', '36.0.0'), jar = join(sdk, 'platforms', 'android-36', 'android.jar');
const run = (cmd, ...args) => execFileSync(cmd, args, { stdio: 'inherit', cwd: out });

rmSync(out, { recursive: true, force: true });
mkdirSync(join(out, 'classes'), { recursive: true });
run(join(bt, 'aapt2'), 'compile', '--dir', join(dir, 'res'), '-o', 'res.zip');
run(join(bt, 'aapt2'), 'link', '-I', jar, '--manifest', join(dir, 'AndroidManifest.xml'), '-A', join(dir, '..', 'ui'), '--java', 'gen', '-o', 'base.apk', 'res.zip');
run('javac', '-encoding', 'UTF-8', '--release', '11', '-Xlint:-options', '-cp', jar, '-d', 'classes',
  join(out, 'gen', 'app', 'controletv', 'R.java'), join(dir, 'src', 'app', 'controletv', 'MainActivity.java'), join(dir, 'src', 'app', 'controletv', 'Fire.java'), join(dir, 'src', 'app', 'controletv', 'Alexa.java'), join(dir, 'src', 'app', 'controletv', 'Instalador.java'));
const classes = readdirSync(join(out, 'classes', 'app', 'controletv')).map(f => join('classes', 'app', 'controletv', f));
run('java', '-cp', join(bt, 'lib', 'd8.jar'), 'com.android.tools.r8.D8', '--release', '--min-api', '26', '--lib', jar, '--output', '.', ...classes);
run(join(bt, 'aapt'), 'add', 'base.apk', 'classes.dex');
run(join(bt, 'zipalign'), '-f', '-p', '4', 'base.apk', 'alinhado.apk');

// Chave de depuração local, com a senha padrão pública do Android. Não serve para publicar em loja.
const ks = join(dir, 'debug.keystore');
if (!existsSync(ks)) run('keytool', '-genkeypair', '-keystore', ks, '-storepass', 'android', '-keypass', 'android', '-alias', 'androiddebugkey', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=Android Debug');
run('java', '-jar', join(bt, 'lib', 'apksigner.jar'), 'sign', '--ks', ks, '--ks-pass', 'pass:android', '--out', join(dir, '..', 'controle-tv.apk'), 'alinhado.apk');
console.log('Pronto: controle-tv.apk');
