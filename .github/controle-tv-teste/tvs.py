"""TVs simuladas: Roku (8060), Samsung (8001/8002) e Google TV (6466/6467), com as mensagens das bibliotecas de referência."""
import asyncio,base64,hashlib,json,os,socket,ssl,sys,threading,http.server
from OpenSSL import SSL,crypto
from cryptography import x509
from google.protobuf.internal.encoder import _VarintBytes
from androidtvremote2 import polo_pb2 as P, remotemessage_pb2 as R
from androidtvremote2.certificate_generator import generate_selfsigned_cert
import websockets
from websockets.asyncio.server import serve
from websockets.http11 import Response
from websockets.datastructures import Headers
which=sys.argv[1]; mode=sys.argv[2] if len(sys.argv)>2 else ''
def log(*a): print(*a,flush=True)
cert,key=generate_selfsigned_cert('tv'); open('/tmp/tv.pem','wb').write(cert+key)
if which=='roku':
    class H(http.server.BaseHTTPRequestHandler):
        protocol_version='HTTP/1.1'
        def out(s,c,b=b''): s.send_response(c); s.send_header('Content-Length',str(len(b))); s.end_headers(); s.wfile.write(b)
        def do_GET(s):
            if 'device-info' in s.path: s.out(200,b'<?xml version="1.0"?><device-info><user-device-name>Sala Roku</user-device-name><power-mode>PowerOn</power-mode></device-info>')
            else: s.out(200,'<apps><app id="12" type="appl" version="1">Netflix</app><app id="837" type="appl">YouTube</app><app id="555" subtype="x">Globoplay: Novelas</app></apps>'.encode())
        def do_POST(s):
            log('ROKU',s.path); s.out(403 if mode=='limited' and 'keypress' in s.path else 200)
        def log_message(s,*a): pass
    http.server.ThreadingHTTPServer(('0.0.0.0',8060),H).serve_forever()
if which=='samsung':
    async def h(ws):
        q=ws.request.path; secure=ws.local_address[1]==8002; tok='token=777' in q
        log('SAMSUNG abre',ws.local_address[1],'token' if tok else 'sem token',base64.b64decode(q.split('name=')[1].split('&')[0].replace('%3D','=')).decode())
        if not tok: await asyncio.sleep(.3)
        await ws.send(json.dumps({'event':'ms.channel.connect','data':{'id':'x','token':'777'} if secure else {'id':'x'}}))
        async for m in ws:
            p=json.loads(m)['params']; log('SAMSUNG',p['TypeOfRemote'],p.get('DataOfCmd'),base64.b64decode(p['Cmd']).decode() if p['TypeOfRemote']=='SendInputString' else p['Cmd'])
    def pr(conn,req):
        if req.headers.get('Upgrade'): return None
        if req.path=='/api/v2/': return Response(200,'OK',Headers({'Content-Type':'application/json','Connection':'close'}),b'{"device":{"name":"[TV] Quarto","type":"Samsung SmartTV"},"name":"[TV] Quarto"}')
        return Response(404,'NF',Headers({'Connection':'close'}),b'')
    async def main():
        c=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); c.load_cert_chain('/tmp/tv.pem')
        async with serve(h,'0.0.0.0',8001,process_request=pr):
            if mode=='2016': await asyncio.Future()
            async with serve(h,'0.0.0.0',8002,ssl=c): await asyncio.Future()
    asyncio.run(main())
if which=='google':
    paired=set(); tvc=x509.load_pem_x509_certificate(cert)
    ib=lambda v:v.to_bytes((v.bit_length()+7)//8,'big')
    def ctx(check):
        c=SSL.Context(SSL.TLS_SERVER_METHOD); c.use_certificate_file('/tmp/tv.pem'); c.use_privatekey_file('/tmp/tv.pem')
        c.set_verify(SSL.VERIFY_PEER|SSL.VERIFY_FAIL_IF_NO_PEER_CERT,lambda conn,crt,e,d,ok:(not check) or crt.digest('sha256') in paired); return c
    def rd(s):
        n=sh=0
        while True:
            b=s.recv(1)[0]; n|=(b&127)<<sh; sh+=7
            if b<128: break
        d=b''
        while len(d)<n: d+=s.recv(n-len(d))
        return d
    def wr(s,m): d=m.SerializeToString(); s.sendall(_VarintBytes(len(d))+d)
    def pair(s):
        def ok():
            m=P.OuterMessage(); m.protocol_version=2; m.status=200; return m
        def get(f):
            m=P.OuterMessage(); m.ParseFromString(rd(s)); assert m.HasField(f) and m.protocol_version==2 and m.status==200,m; return m
        m=get('pairing_request'); log('GOOGLE pede parear',m.pairing_request.client_name,m.pairing_request.service_name); r=ok(); r.pairing_request_ack.SetInParent(); wr(s,r)
        m=get('options'); assert m.options.input_encodings[0].type==3 and m.options.input_encodings[0].symbol_length==6 and m.options.preferred_role==1; r=ok(); r.options.preferred_role=1; wr(s,r)
        m=get('configuration'); assert m.configuration.encoding.symbol_length==6 and m.configuration.client_role==1; r=ok(); r.configuration_ack.SetInParent(); wr(s,r)
        c=s.get_peer_certificate(); cc=c.to_cryptography().public_key().public_numbers(); t=tvc.public_key().public_numbers(); nonce=os.urandom(2)
        hs=hashlib.sha256(ib(cc.n)+ib(cc.e)+ib(t.n)+ib(t.e)+nonce).digest(); open('/tmp/codigo','w').write((hs[:1]+nonce).hex())
        m=get('secret'); good=m.secret.secret==hs; log('GOOGLE segredo',good); r=ok()
        if good: paired.add(c.digest('sha256')); r.secret_ack.secret=hs
        else: r.status=402
        wr(s,r)
    def remote(s):
        m=R.RemoteMessage(); m.remote_configure.code1=639; m.remote_configure.device_info.model='X'; wr(s,m)
        def loop():
            while True:
                m=R.RemoteMessage(); m.ParseFromString(rd(s))
                if m.HasField('remote_configure'): log('GOOGLE configurado',m.remote_configure.code1,m.remote_configure.device_info.package_name); r=R.RemoteMessage(); r.remote_set_active.SetInParent(); wr(s,r)
                elif m.HasField('remote_set_active'):
                    log('GOOGLE ativo',m.remote_set_active.active); r=R.RemoteMessage(); r.remote_start.started=True; wr(s,r)
                    r=R.RemoteMessage(); r.remote_set_volume_level.volume_level=11; r.remote_set_volume_level.volume_max=50; wr(s,r)
                    r=R.RemoteMessage(); r.remote_ime_key_inject.app_info.counter=4; r.remote_ime_key_inject.text_field_status.counter_field=9; wr(s,r)
                    r=R.RemoteMessage(); r.remote_ping_request.val1=33; wr(s,r)
                elif m.HasField('remote_ping_response'): log('GOOGLE pong',m.remote_ping_response.val1)
                elif m.HasField('remote_key_inject'): log('GOOGLE tecla',R.RemoteKeyCode.Name(m.remote_key_inject.key_code),R.RemoteDirection.Name(m.remote_key_inject.direction))
                elif m.HasField('remote_app_link_launch_request'): log('GOOGLE app',m.remote_app_link_launch_request.app_link)
                elif m.HasField('remote_ime_batch_edit'): e=m.remote_ime_batch_edit; log('GOOGLE texto',e.ime_counter,e.field_counter,e.edit_info[0].text_field_status.value)
        loop()
    def srv(port,check,fn):
        l=socket.socket(); l.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); l.bind(('0.0.0.0',port)); l.listen(5)
        while True:
            c,_=l.accept()
            def one(c=c):
                s=SSL.Connection(ctx(check),c); s.set_accept_state()
                try: s.do_handshake(); fn(s)
                except SSL.Error as e:
                    if port==6466 and 'verif' in str(e): log('GOOGLE recusa celular desconhecido')
                except (IndexError,OSError): pass
                except Exception as e: log('ERRO',type(e).__name__,e)
                finally: c.close()
            threading.Thread(target=one,daemon=True).start()
    threading.Thread(target=srv,args=(6467,False,pair),daemon=True).start(); srv(6466,True,remote)
