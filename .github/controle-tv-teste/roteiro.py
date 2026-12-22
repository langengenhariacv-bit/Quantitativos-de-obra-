import os, re, subprocess, sys, time
AQUI = os.path.dirname(os.path.abspath(__file__)); APP = 'br.lang.controletv'; falhas = []
def adb(*a, entrada=None): return subprocess.run(['adb', *a], input=entrada, capture_output=True, text=True).stdout
def tela():
    for _ in range(6):
        adb('shell', 'uiautomator', 'dump', '/sdcard/d.xml'); x = adb('shell', 'cat', '/sdcard/d.xml')
        if 'Controle TV' in x: return x
        time.sleep(2)
    return x
def toca(texto):
    x = tela()
    for n in re.findall(r'<node[^>]*>', x):
        t = re.search(r' text="([^"]*)"', n)[1].strip(); d = re.search(r'content-desc="([^"]*)"', n)[1].strip()
        rid = re.search(r'resource-id="([^"]*)"', n)[1]
        if texto in (t, d) or (rid and texto == '#' + rid) or t.endswith(' ' + texto):
            a, b, c, e = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
            adb('shell', 'input', 'tap', str((a + c) // 2), str((b + e) // 2)); return True
    print('   não achei na tela:', texto); return False
def confere(nome, ok): print('  ', 'OK ' if ok else 'ERRO', nome, flush=True); (None if ok else falhas.append(nome))
def roda(marca, comando, extra=''):
    print('####', marca, flush=True)
    log = open(f'/tmp/{marca}.log', 'w+'); tv = subprocess.Popen(comando, stdout=log, stderr=subprocess.STDOUT, cwd=AQUI, stdin=subprocess.PIPE); time.sleep(3)
    ler = lambda: open(f'/tmp/{marca}.log').read()
    adb('shell', 'am', 'force-stop', APP); adb('shell', 'run-as', APP, 'mkdir', '-p', 'shared_prefs')
    adb('shell', 'run-as', APP, 'sh', '-c', "'cat > shared_prefs/controle_tv.xml'",
        entrada=f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name='ip'>10.0.2.2</string><string name='brand'>{marca}</string>{extra}</map>")
    adb('emu', 'sensor', 'set', 'gyroscope', '0:0:0'); adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity'); time.sleep(9)
    def textos(q): print('     ', q, [t for t in re.findall(r' text="([^"]+)"', tela())][:14], 'pid', adb('shell', 'pidof', APP).strip(), flush=True)
    if marca == 'google':
        textos('antes do código')
        codigo = open('/tmp/codigo').read() if os.path.exists('/tmp/codigo') else ''
        open('/tmp/google-codigo.png', 'wb').write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout)
        confere('TV mostra o código', bool(codigo)); toca('#code'); time.sleep(2); adb('shell', 'input', 'text', codigo.upper()); time.sleep(1); open('/tmp/google-codigo.png', 'wb').write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout); textos('digitado'); adb('shell', 'input', 'keyevent', '66'); time.sleep(5); textos('enviado')
        adb('shell', 'input', 'keyevent', '111'); adb('shell', 'am', 'force-stop', APP); adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity'); time.sleep(7)
        confere('reabre já pareado', 'GOOGLE ativo' in ler())
    x = tela(); confere('conectado na tela', re.search(r'text="Wi-Fi( · [A-Z][^"]*)?"', x) is not None)
    antes = ler(); toca('▲'); time.sleep(1.5); confere('seta para cima', re.search(r'UP|Up', ler()[len(antes):]) is not None)
    antes = ler(); toca('Varinha'); time.sleep(1.5); adb('emu', 'sensor', 'set', 'gyroscope', '0:-1:0'); time.sleep(2); adb('emu', 'sensor', 'set', 'gyroscope', '0:0:0'); time.sleep(1)
    novo = ler()[len(antes):]; confere('varinha para a direita', re.search(r'RIGHT|Right|dx:[1-9]', novo) is not None and not re.search(r'LEFT|Left|dx:-', novo))
    print('     ', novo.replace('\n', ' ; ')[:400])
    open(f'/tmp/{marca}.png', 'wb').write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout)
    confere('app não fechou', bool(adb('shell', 'pidof', APP).strip())); tv.kill(); print(adb('logcat', '-d', '-b', 'crash')[-3000:], '\n'.join(l[:220] for l in adb('logcat', '-d').splitlines() if APP in l and re.search(r'Killing|died|Force|Start proc|START|ANR|finish|Displayed', l))[-2500:]); adb('logcat', '-b', 'crash', '-c'); print('      TV:', ler().replace('\n', ' ; ')[:700])
py = [sys.executable, 'tvs.py']
time.sleep(60)  # deixa o emulador terminar as atualizações do Google
roda('samsung', py + ['samsung']); roda('roku', py + ['roku'])
roda('lg', ['node', 'tv.js', 'nova'], "<string name='clientKey'>antiga</string>")
roda('google', py + ['google'])
print('FALHAS:', falhas or 'nenhuma'); sys.exit(bool(falhas))
