#!/usr/bin/env python3
"""Gera assets/ir.json (códigos infravermelhos por marca) a partir do Flipper-IRDB (CC0).

Uso: git clone --depth 1 https://github.com/Lucaslhm/Flipper-IRDB
     python3 gerar_ir.py Flipper-IRDB ../android/app/src/main/assets/ir.json
"""
import collections, glob, json, os, re, sys

NOMES = {
    'POWER': 'power on_off power_toggle on/off',
    'MUTE': 'mute muting',
    'VOLUMEUP': 'vol_up vol+ volup volume_up volume+ v+',
    'VOLUMEDOWN': 'vol_dn vol_down vol- voldown volume_down volume- vol_dwn v-',
    'CHANNELUP': 'ch_next ch_up ch+ chan_up channel_up channel+ pr_up',
    'CHANNELDOWN': 'ch_prev ch_down ch- chan_down channel_down channel- ch_dn pr_down',
    'UP': 'up arrow_up up_arrow arrowup cursor_up',
    'DOWN': 'down arrow_down down_arrow arrowdown cursor_down dwn dn',
    'LEFT': 'left arrow_left left_arrow arrowleft cursor_left',
    'RIGHT': 'right arrow_right right_arrow arrowright cursor_right',
    'ENTER': 'ok select enter ent',
    'BACK': 'back return ret',
    'HOME': 'home smart_hub smart smart_tv smarttv',
    'MENU': 'menu settings setup',
    'EXIT': 'exit',
    'INFO': 'info display',
    'INPUT': 'source input sources tv/av tv_av tv/video tv_video imput',
    'PLAY': 'play play_pause play/pause playpause',
    'PAUSE': 'pause play_pause play/pause playpause',
}
for n in range(10):
    NOMES[str(n)] = f'{n} num_{n} digit_{n}'
APELIDO = {}
for tecla, nomes in NOMES.items():
    for ordem, nome in enumerate(nomes.split()):
        APELIDO.setdefault(nome, []).append((ordem, tecla))
CHAVES = ('POWER', 'MUTE', 'VOLUMEUP', 'VOLUMEDOWN', 'UP')
PROTOCOLOS = {'NEC', 'NECext', 'Samsung32', 'RC5', 'RC5X', 'RC6', 'SIRC', 'SIRC15', 'SIRC20', 'Kaseikyo', 'RCA'}
# Marcas vendidas no Brasil que usam os códigos de outra fabricante.
COPIAS = {
    'Semp Toshiba': ['Toshiba', 'TCL'], 'Semp TCL': ['TCL', 'Toshiba'],
    'Philco': ['TCL', 'Onn'], 'AOC': ['TCL', 'Philips'], 'Roku TV': ['TCL', 'Onn'],
}
PRIMEIRO = ['LG', 'Samsung', 'TCL', 'Philips', 'Sony', 'Panasonic', 'AOC', 'Philco', 'Toshiba', 'Hisense',
            'Sharp', 'CCE', 'Gradiente', 'Mitsubishi', 'JVC', 'Sanyo', 'Haier']


def numero(texto):
    return int.from_bytes(bytes(int(p, 16) for p in texto.split()), 'little')


def ler(arquivo):
    achadas = {}
    texto = open(arquivo, errors='ignore').read()
    for m in re.finditer(r'name: *(.+)\ntype: parsed\nprotocol: *(\S+)\naddress: *([0-9A-F ]+)\ncommand: *([0-9A-F ]+)', texto):
        nome = m[1].strip().lower().replace(' ', '_')
        proto, end, cmd = m[2], numero(m[3]), numero(m[4])
        if proto not in PROTOCOLOS or nome not in APELIDO:
            continue
        if proto == 'NECext':
            # Arquivos antigos guardam só o primeiro byte; o segundo é o inverso dele.
            if cmd < 256:
                cmd |= (~cmd & 255) << 8
            if end < 256 and '_Converted_' in arquivo:
                end |= (~end & 255) << 8
        for ordem, tecla in APELIDO[nome]:
            if tecla not in achadas or ordem < achadas[tecla][0]:
                achadas[tecla] = (ordem, f'{proto}:{end:X}:{cmd:X}')
    return {t: c for t, (_, c) in achadas.items()}


def main(raiz, saida):
    arquivos = collections.defaultdict(list)
    for f in sorted(glob.glob(raiz + '/TVs/**/*.ir', recursive=True)):
        marca = os.path.relpath(f, raiz + '/TVs').split(os.sep)[0]
        if marca not in ('Hotels', 'Android', 'Disney', 'Bose', 'Fetch'):
            arquivos[marca.replace('_', ' ')].append(f)
    for marca, pasta in {'Philco': 'CSV/P/Philco', 'AOC': '*/A/AOC', 'CCE': 'CSV/C/Cce/TV*', 'Gradiente': 'CSV/G/Gradiente/*',
                         'Mitsubishi': 'CSV/M/Mitsubishi/TV*'}.items():
        for f in sorted(glob.glob(f'{raiz}/_Converted_/{pasta}/**/*.ir', recursive=True)):
            arquivos[marca].append(f)
    marcas, conjuntos, uso = {}, [], []
    for marca, lista in arquivos.items():
        grupos = []
        for f in lista:
            teclas = ler(f)
            if sum(k in teclas for k in CHAVES) < 2:
                continue
            for g in grupos:
                comum = [k for k in CHAVES if k in g[1] and k in teclas]
                if comum and all(g[1][k] == teclas[k] for k in comum):
                    g[0] += 1
                    for k, v in teclas.items():
                        g[1].setdefault(k, v)
                    break
            else:
                grupos.append([1, teclas])
        grupos.sort(key=lambda g: (-g[0], -len(g[1])))
        ids = []
        for vezes, teclas in grupos:
            igual = next((i for i, c in enumerate(conjuntos) if all(c.get(k) == teclas.get(k) for k in CHAVES + ('ENTER', 'LEFT'))), None)
            if igual is None:
                igual = len(conjuntos)
                conjuntos.append(dict(teclas))
                uso.append(0)
            else:
                for k, v in teclas.items():
                    conjuntos[igual].setdefault(k, v)
            uso[igual] += vezes
            if igual not in ids:
                ids.append(igual)
        if ids:
            marcas[marca] = ids
    base = dict(marcas)
    for marca, fontes in COPIAS.items():
        ids = list(marcas.get(marca, []))
        for fonte in fontes:
            ids += [i for i in base[fonte][:5] if i not in ids]
        marcas[marca] = ids
    ordem = []
    for marca in PRIMEIRO:
        ordem += [i for i in marcas.get(marca, [])[:2] if i not in ordem]
    ordem += [i for i in sorted(range(len(conjuntos)), key=lambda i: -uso[i]) if i not in ordem]
    # O controle da LG tem dois botões de menu; este é o de configurações, igual ao da tela.
    conjuntos[marcas['LG'][0]]['MENU'] = 'NEC:4:43'
    dados = {'marcas': dict(sorted(marcas.items(), key=lambda m: m[0].lower())), 'todos': ordem, 'conjuntos': conjuntos}
    json.dump(dados, open(saida, 'w'), separators=(',', ':'), ensure_ascii=False)
    print(len(marcas), 'marcas,', len(conjuntos), 'conjuntos')
    return dados


if __name__ == '__main__':
    main(*sys.argv[1:])
