from rec import *; import threading,base64
def T(name,code,r,want=None):
    c,b=r; e=b.get('error') if isinstance(b,dict) else b; msg=e.get('message') if isinstance(e,dict) else e
    print('OK ' if c==code else 'BAD',name,c,'' if c<400 else msg if msg else b)
    return b
n=str(int(time.time())%100000); base={'bot_path':'Queue tests/Q Worker.flow.json','pool_id':pool()[0],'max_attempts':2}
Q=lambda k:T('make '+k.get('name','-')[:20],200,call('POST','queues',{**base,**k})).get('id')
q=Q({'name':'A main '+n}); q2=Q({'name':'A other '+n})
for k,v in {'name':['',' ','x'*300,'A main '+n],'max_attempts':[0,-1,1000,'two',1.5],'sla_minutes':[-1,'x'],'retry_delay_seconds':[-5,10**9],'max_runners':[-1,'a'],'share_weight':[0,-1,999],'window_from':['25:00','9'],'time_zone':['Mars/Base'],'dead_letter_queue':['nope'],'pool_id':['nope'],'bot_path':['nope.flow.json'],'deadline_minutes':[-1],'model_id':['nope']}.items():
    for x in v: T(f'{k}={str(x)[:12]}',400,call('POST','queues',{**base,'name':f'A bad {k} {n}',**({'window_to':'10:00'} if k=='window_from' else {}),k:x}))
T('dead letter itself',400,call('PUT','queues/'+q,{**base,'name':'A main '+n,'dead_letter_queue':q}))
I=f'queues/{q}/items'
for nm,b in {'no items':{},'empty':{'items':[]},'not a list':{'items':'x'},'item is text':{'items':['x']},'prio text':{'items':[{'a':1,'_priority':'high'}]},'long ref':{'items':[{'a':1,'_reference':'r'*201}]},'bad deadline':{'items':[{'a':1,'_deadline':'soon'}]}}.items(): T('add '+nm,400,call('POST',I,b))
T('add unicode',200,call('POST',I,{'items':[{'ref':'請求書 äöü 🙂','_reference':'فاتورة'}]}))
T('big value',400,call('POST',I,{'items':[{'a':'x'*120000}]}))
t=time.time(); b=T('csv 10,000',200,call('POST',I+'/csv',{'csv':'reference,amount\n'+'\n'.join(f'R{i},{i}' for i in range(10000))})); print('   ',str(b)[:200],round(time.time()-t,1),'s')
for nm,c in {'empty':'','header only':'a,b\n','short row':'a,b\n1\n','extra cell':'a,b\n1,2,3\n','quotes':'a,b\n"x, ""y""\nz",2\n','unclosed':'a,b\n"x,2\n','semicolon':'a;b\n1;2\n','bom':'\ufeffa,b\n1,2\n','blank lines':'a,b\n1,2\n\n\n3,4\n','twice col':'a,a\n1,2\n','null':None}.items():
    r=call('POST',f'queues/{q2}/items/csv',{'csv':c}); print('   csv',nm,r[0],json.dumps(r[1])[:230])
print('   q2 items',[i['data'] for i in items(q2)])
i=items(q2)[0]['id']; P=f'queues/{q2}/items/{i}'
for nm,b,c in (('status nonsense',{'status':'flying'},400),('until past',{'status':'deferred','defer_until':'2020-01-01T00:00:00Z'},400),('data text',{'data':'x'},400)): T('item '+nm,c,call('PUT',P,b))
res=[]
def w(j): res.append(call('POST',f'queues/{q2}/items',{'items':[{'j':j,'_reference':'SAME','_if_exists':'skip'}]})[0])
h=[threading.Thread(target=w,args=(j,)) for j in range(8)]; [x.start() for x in h]; [x.join() for x in h]; print('   same reference 8x at once',res,sum(1 for i in items(q2) if i['reference']=='SAME'))
d=ok('GET','queues/'+q); print('   version field',d.get('version'),list(d)[:60])
o=[x['data'].get('amount') for x in ok('GET',I+'?limit=30&sort=created&dir=asc')['items'] for x in [dict(x,data=json.loads(x['data']))]]; print('   order',o)
t=time.time(); print('   export',call('GET',f'queues/{q}/items/export')[0],round(time.time()-t,1),'s','list',end=' '); t=time.time(); ok('GET',I+'?limit=100&offset=9000'); print(round(time.time()-t,2),'s')
for role,port in (('runner',8813),('viewer',8814),('builder',8812)):
    print('   ',role,{f'{m} {p.split("/")[-1][:9]}':call(m,p,b,port)[0] for m,p,b in (('GET','queues',None),('GET',I+'?limit=1',None),('POST',I,{'items':[{'a':1}]}),('POST',f'queues/{q}/start',{}),('PUT','queues/'+q,{**base,'name':'hack'}),('DELETE',f'queues/{q2 if port==8812 else q}',None),('GET',f'queues/{q}/export',None))})
T('delete with items',200,call('DELETE','queues/'+q)); T('get deleted',404,call('GET','queues/'+q)); T('add to deleted',404,call('POST',I,{'items':[{'a':1}]}))
