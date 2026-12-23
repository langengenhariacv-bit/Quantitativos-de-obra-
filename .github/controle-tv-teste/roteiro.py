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

# ---------- 2.1: instalação do zero, quedas, OK da varinha e botões de vídeo ----------
print('#### lg 2.1', flush=True)
saida = '/tmp/lg21.log'; open(saida, 'w').close(); ler = lambda: open(saida).read()
liga = lambda: subprocess.Popen(['node', 'tv.js', 'nova'], stdout=open(saida, 'a'), stderr=subprocess.STDOUT, cwd=AQUI, stdin=subprocess.PIPE)
def novo(acao, espera=1.5):
    antes = len(ler()); acao(); time.sleep(espera); return ler()[antes:].replace('\n', ' ; ')
def arrasta(): adb('shell', 'input', 'swipe', '540', '1900', '540', '900', '300'); time.sleep(1)
adb('shell', 'am', 'force-stop', APP); adb('shell', 'pm', 'clear', APP); adb('shell', 'run-as', APP, 'mkdir', '-p', 'shared_prefs')
adb('shell', 'run-as', APP, 'sh', '-c', "'cat > shared_prefs/controle_tv.xml'", entrada="<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name='ip'>10.0.2.2</string><string name='brand'>lg</string></map>")
tv = liga(); time.sleep(2); adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity'); time.sleep(9)
confere('do zero: um pedido só na TV', ler().count('PEDIDO') == 1); confere('do zero: seta', 'UP' in novo(lambda: toca('▲')))
tv.kill(); time.sleep(3); tv = liga(); time.sleep(12)
r = novo(lambda: toca('▼')); confere('TV caiu e voltou com o app aberto: seta', 'DOWN' in r); print('     ', r)
adb('shell', 'input', 'keyevent', '26'); time.sleep(2); tv.kill(); time.sleep(4); tv = liga(); time.sleep(4)
adb('shell', 'input', 'keyevent', '224'); adb('shell', 'wm', 'dismiss-keyguard'); time.sleep(3)
r = novo(lambda: toca('◀')); confere('celular bloqueado e desbloqueado: seta', 'LEFT' in r); print('     ', r)
toca('Varinha'); time.sleep(1); r = novo(lambda: toca('OK')); confere('botão OK da varinha', 'ENTER' in r or 'click' in r); print('     ', r); toca('Setas'); time.sleep(1)
r = novo(lambda: toca('Pular abertura')); confere('Pular abertura', 'ENTER' in r)
r = novo(lambda: toca('Ir ao final'), 1); r += novo(lambda: toca('Assistir daqui'), 2); confere('Ir ao final', r.count('RIGHT') > 5 and r.rstrip(' ;').endswith('ENTER')); print('      setas enviadas:', r.count('RIGHT'), '| fim:', r[-40:])
for _ in range(4): arrasta()
toca('Enviar diagnóstico'); time.sleep(3); x = adb('shell', 'uiautomator', 'dump', '/sdcard/e.xml') and adb('shell', 'cat', '/sdcard/e.xml')
confere('diagnóstico abre o compartilhamento', 'Enviar diagn' in x or 'webOS' in x); print('     ', re.findall(r'text="([^"]*(?:Controle TV 2|webOS)[^"]*)"', x)[:1])
print(adb('logcat', '-d', '-b', 'crash')[-2500:]); confere('app sem queda', 'br.lang.controletv' not in adb('logcat', '-d', '-b', 'crash'))
tv.kill()
print('FALHAS:', falhas or 'nenhuma'); sys.exit(bool(falhas))
