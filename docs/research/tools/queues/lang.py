import sys,json,time,urllib.request,urllib.error,urllib.parse
from tapi import call
def st(m,p,b=None,port=8811):
    r=urllib.request.Request(f'http://127.0.0.1:{port}/studio/api/{p}',None if b is None else json.dumps(b).encode(),{'content-type':'application/json','X-OOA-Request':'1'},method=m)
    try:
        x=urllib.request.urlopen(r,timeout=100); t=x.read(); return 200,(json.loads(t) if t[:1] in b'{[' else (t[:120],dict(x.headers)))
    except urllib.error.HTTPError as e:
        t=e.read()
        try: return e.code,json.loads(t).get('error')
        except Exception: return e.code,t[:200]
if __name__=='__main__':
    print(st('GET','cr/status'))
    for folder,name in (('Büro','Prüfung der Rechnungen'),('総務部','請求書'),('総務部','注文書'),('المالية','فواتير')):
        r=st('POST','files/folder',{'parent':'','name':folder}); print('folder',r)
        r=st('POST','files/bot',{'parent':folder,'name':name}); print('agent',r)
        p=folder+'/'+name+'.flow.json'
        s,i=st('GET','item?path='+urllib.parse.quote(p)); f=json.loads(i['text']) if s==200 else None
        if not f: print(i); continue
        f['steps']=[{'id':'s1','type':'action','action':'ooa.core/log','params':{'message':'Grüße 請求書 مرحبا'}}] if False else f.get('steps',[])
        print(' id',f['id'],'name',f['name'],'keys',list(f))
        print(' run',st('POST','run',{'flow':f})[1].get('result',{}).get('status'))
        print(' checkin',st('POST','cr/checkin',{'local':p,'comment':'erste','production':True}))
    print(call('GET','repo?limit=5')[0]); 
