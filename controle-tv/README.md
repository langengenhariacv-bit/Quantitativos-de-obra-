# Controle TV

Controle remoto para TV, sem anúncios, que funciona de dois jeitos:

- **Wi-Fi**, com o sistema da TV reconhecido sozinho:

  | Sistema | TVs | Pareamento |
  | --- | --- | --- |
  | LG webOS | LG de 2014 em diante | aceitar na tela |
  | Samsung Tizen | Samsung de 2016 em diante | aceitar na tela |
  | Roku | AOC, Philco, TCL, Semp e outras com Roku | nenhum; o controle por aplicativos precisa estar ativado na TV |
  | Google TV / Android TV | Sony, TCL, Philips, Semp, Xiaomi, Chromecast... | código de 6 letras e números |

- **Varinha**: na aba Varinha, o giro do celular move o ponteiro da TV (LG). Nas outras
  marcas e no infravermelho, cada 9 graus de giro valem uma seta. Tem um botão OK grande;
  segurar a área da varinha solta o ponteiro e arrastar rola a tela.
- **Netflix e outros vídeos**: *Pular abertura* dá OK na opção que a TV mostra; *Ir ao final*
  segura a seta para a direita até você tocar em *Assistir daqui*.
- **Reconexão automática**: se a conexão cair, o app volta sozinho e envia o botão apertado
  nesse meio-tempo. *Enviar diagnóstico*, no fim da tela, mostra o que aconteceu.
- **Pelo Wi-Fi**: setas, volume, canais, mídia, atalhos de apps (Netflix, YouTube,
  Prime, Disney+, Globoplay), entradas e digitação de texto. Só na LG:
  - **Touchpad**: na aba 🖱 Touchpad, arraste o dedo para mover o ponteiro da TV,
    toque para clicar e role com dois dedos ou na faixa ⇕.
  - **Volume na tela**: mostra o volume atual da TV e se está no mudo; arraste a
    barra para ir direto ao volume desejado.
- **Infravermelho** (celulares com emissor IR, como o POCO X7 Pro), com códigos de mais
  de 100 marcas. Escolha a marca no fim da tela e teste os códigos até a TV reagir. Liga a TV,
  setas, volume, canais, números e menus, sem precisar de rede.

No modo **Automático**, o app usa o Wi-Fi quando está conectado e o
infravermelho quando não está. Para ligar a TV desligada, ele usa o
infravermelho e depois volta a se conectar pelo Wi-Fi.

## Baixar o APK

O GitHub compila o app sozinho a cada alteração nesta pasta.

1. No GitHub, abra a aba **Actions** do repositório e entre no workflow
   **Controle TV (APK)**.
2. Abra a execução mais recente que terminou com ✅ e baixe o arquivo
   `controle-tv-apk` na seção **Artifacts**.
3. Extraia o `app-debug.apk` do zip e passe para o celular (cabo, Drive ou
   WhatsApp).
4. No celular, abra o APK e permita a instalação de **fontes desconhecidas**
   quando o Android pedir.

## Versão web (iPhone e outros celulares)

A mesma tela também funciona no navegador, só pelo Wi-Fi (o iPhone não tem
infravermelho). O workflow **Controle TV (web)** publica a versão web no
GitHub Pages sempre que a pasta `controle-tv/` muda na `main`:

https://langengenhariacv-bit.github.io/Quantitativos-de-obra-/

No iPhone:

1. Abra o link no **Safari** e toque em Compartilhar → **Adicionar à Tela de
   Início**.
2. Digite o IP da TV e toque em **Conectar**. Se aparecer o aviso do
   certificado, toque no link indicado, depois em **Mostrar detalhes →
   Visitar este site**, volte e conecte de novo.
3. Se o iPhone pedir acesso à **rede local**, permita.

A versão web só funciona com TVs LG, de 2018 em diante, que aceitam conexão
segura na porta 3001.

## Primeiro uso

1. Para o infravermelho, aponte o celular para a TV e toque em ⏻.
2. Para o Wi-Fi, o app procura a TV sozinho na primeira vez. Depois, é só
   tocar em **🔍 Procurar TV na rede**, no cartão **Conexão**. Se ele não
   achar, digite o IP da TV (Configurações → Geral → Rede → Wi-Fi →
   Configurações avançadas) e toque em **Conectar**. Aceite o pedido que
   aparece na tela da TV. O app guarda o pareamento.

## Compilar no computador

Precisa do JDK 17 e do Android SDK (o Android Studio instala os dois).

```
cd controle-tv/android
./gradlew assembleDebug
```

O APK fica em `app/build/outputs/apk/debug/app-debug.apk`.

## Como funciona

- `app/src/main/assets/index.html`: a tela do controle.
- `TvDriver.java`: o que cada marca precisa saber fazer; `SamsungTv.java`, `RokuTv.java`
  (porta 8060) e `GoogleTv.java` (portas 6466 e 6467) são as outras marcas.
- `AirMouse.java`: lê o giroscópio; a conta que vira movimento fica em `tvTurn`, no
  `index.html`, e é a mesma no iPhone.
- `LgTv.java`: o protocolo SSAP da LG. Usa `wss://IP:3001` e, se não der,
  `ws://IP:3000`. Aceita o certificado oficial das TVs LG; para outros
  modelos, guarda o certificado da primeira conexão e exige o mesmo depois.
- `TvFinder.java`: procura TVs por SSDP e mDNS e, se não achar, endereço por endereço;
  identifica o sistema pela porta que responde.
- `IrBlaster.java` e `IrCodec.java`: enviam os códigos de `assets/ir.json` pelo
  `ConsumerIrManager` do Android. A base vem do Flipper-IRDB (CC0) e é refeita com
  `ferramentas/gerar_ir.py`.
