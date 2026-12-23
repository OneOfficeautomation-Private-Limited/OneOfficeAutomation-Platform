import json,urllib.request,urllib.error
def call(m,p,b=None,port=8811):
    r=_call(m,p,b,port)
    return _call(m,p,b,port) if r[0]==502 else r
def _call(m,p,b=None,port=8811):
    r=urllib.request.Request(f'http://127.0.0.1:{port}/api/{p}',None if b is None else json.dumps(b).encode(),{'content-type':'application/json','X-OOA-Request':'1'},method=m)
    try:
        t=urllib.request.urlopen(r,timeout=60).read(); return 200,(json.loads(t) if t[:1] in b'{[' else t[:200])
    except urllib.error.HTTPError as e:
        t=e.read(); 
        try: return e.code,json.loads(t)
        except Exception: return e.code,t[:200]
