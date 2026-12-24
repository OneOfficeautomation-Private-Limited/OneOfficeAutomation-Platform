from rec import *; from run import start,kill; recorder(); P,ds=pool()
def chk(n,ok_,why=''): print('OK ' if ok_ else 'BAD',n,'' if ok_ else why,flush=True)
q,n=queue('Q13'); I=f'queues/{q}/items'; add(q,[{'ref':'x','mode':'ok','secs':25},{'ref':'y'}])
roles={'owner':('user:bobby',8812),'participant':('user:runa',8813),'consumer':('user:runa',8813),'remover':('user:runa',8813)}
print('people',[ (u.get('username'),u.get('role')) for u in ok('GET','users')['users']][:6])
for rl,(who,port) in roles.items():
    r=call('PUT',f'queues/{q}/members',{'members':[{'principal':'user:admin','role':'owner'},{'principal':who,'role':rl}]})
    if r[0]!=200: print(rl,r); continue
    y=ok('POST',I,{'items':[{'ref':'z'}]})['ids'][0]
    print('  ',rl,{k:call(m,p,b,port)[0] for k,m,p,b in (('see','GET',I,None),('add','POST',I,{'items':[{'a':1}]}),('change','PUT',f'{I}/{y}',{'priority':2}),('defer','POST',I+'/defer',{'ids':[y],'until':'2030-01-01T00:00:00Z'}),('remove','POST',I+'/purge',{'ids':[y]}),('start','POST',f'queues/{q}/start',{}),('settings','PUT','queues/'+q,{'name':n,'max_attempts':1,'bot_path':'Queue tests/Q Worker.flow.json','pool_id':P}))},'outsider sees',call('GET',I,None,8814)[0],'in list',any(x['id']==q for x in call('GET','queues',None,8814)[1]['queues']))
call('PUT',f'queues/{q}/members',{'members':[]}); call('POST',f'queues/{q}/start',{}); start(1); t=time.time()
while not any(e[2]=='x' for e in EV) and time.time()-t<50: time.sleep(.3)
x=[i for i in items(q) if i['data'].get('ref')=='x'][0]; print('during the run',x['status'])
for k,m,p,b in (('delete','POST',I+'/purge',{'ids':[x['id']]}),('delete2','POST',I+'/delete',{'ids':[x['id']]}),('change','PUT',f"{I}/{x['id']}",{'priority':1}),('move','POST',I+'/move',{'ids':[x['id']],'to_queue':q}),('delete queue','DELETE','queues/'+q,None)): r=call(m,p,b); print('  ',k,r[0],str(r[1])[:170])
print('still',[i['status'] for i in items(q) if i['id']==x['id']] if call('GET','queues/'+q)[0]==200 else 'queue gone'); kill(1)
