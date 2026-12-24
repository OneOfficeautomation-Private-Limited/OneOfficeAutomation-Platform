from qlib import *
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import urlparse,parse_qs
EV=[]; L=threading.Lock()
class H(BaseHTTPRequestHandler):
    def do_GET(s):
        u=urlparse(s.path); q=parse_qs(u.query)
        with L: EV.append((time.time(),u.path[1:],q.get('ref',[''])[0],q.get('run',[''])[0]))
        s.send_response(200); s.send_header('content-length','2'); s.end_headers(); s.wfile.write(b'{}')
    def log_message(s,*a): pass
def recorder():
    quiet()
    h=ThreadingHTTPServer(('127.0.0.1',9100),H); threading.Thread(target=h.serve_forever,daemon=True).start()
def pool():
    ds={d['name']:d['id'] for d in ok('GET','devices')['devices']}
    for p in ok('GET','pools')['pools']:
        if p['name']=='Q pool': return p['id'],ds
    return ok('POST','pools',{'name':'Q pool','devices':[ds[f'M{i}'] for i in range(1,5)]})['id'],ds
def quiet():
    for x in ok('GET','queues')['queues']:
        if x['name'].startswith('Q'):
            call('POST',f"queues/{x['id']}/stop",{})
    t=time.time()
    while time.time()-t<45 and any(r['status'] in('running','queued') and str(r.get('source')).startswith('queue') for r in ok('GET','runs?limit=30')['runs']): time.sleep(1)
def queue(name,agent='Q Worker',**k):
    name=f'{name} {int(time.time())%1000000}'
    b={'name':name,'max_attempts':1,'pool_id':pool()[0],**k}
    if agent: b['bot_path']='Queue tests/'+agent+'.flow.json'
    return ok('POST','queues',b)['id'],name
def add(q,items): return ok('POST',f'queues/{q}/items',{'items':items})
def counts(q): return ok('GET',f'queues/{q}').get('counts') or ok('GET',f'queues/{q}')
def items(q):
    r=_items(q)
    for i in r:
        if isinstance(i.get('data'),str): i['data']=json.loads(i['data'])
    return r
def _items(q):
    out=[];o=0
    while True:
        r=ok('GET',f'queues/{q}/items?limit=500&offset={o}')['items']; out+=r; o+=500
        if len(r)<500: return out
def wait(q,secs,done=lambda c:not(c.get('new',0)+c.get('in_progress',0)+c.get('retry',0)+c.get('deferred',0))):
    t=time.time()
    while time.time()-t<secs:
        c=counts(q)
        if done(c): return c
        time.sleep(1)
    return counts(q)
