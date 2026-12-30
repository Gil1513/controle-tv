# O que falta configurar

## Botão "Ligar" a TV (ainda não existe no app)
1. Na TV: Ajustes gerais > EasyLink. Deixe **EasyLink** e **Controle remoto do EasyLink** em Ativ. e o último item, **Dispositivos de d…**, em Desat.
2. Passe o cabo USB de energia do Fire TV Stick da TV para um carregador na tomada, sem tirar o Stick do HDMI. Hoje ele apaga junto com a TV.
3. Testar: desligar a TV, ver se o Stick continua na rede e mandar ele acordar (HDMI-CEC). Só então criar o botão.

Já testado: Wake-on-LAN com a TV desligada não funcionou. Verificar se existe "Ligar com Wi-Fi (WoWLAN)" em Rede.

## Publicar uma versão nova
Aumente `versionCode` e `versionName` em `android/AndroidManifest.xml`, faça o commit e rode `node publicar.mjs`. O app avisa e instala.

Guarde uma cópia de `android/debug.keystore` e não a publique: sem ela o celular recusa as atualizações.

## Teclado na TV Philips
A TV tem a rota `input/textentry`. Falta testar com um campo de digitação aberto nela.
