from rec import *; quiet(); q,n=queue('Q14 late',agent=None,sla_minutes=1); add(q,[{'a':1},{'a':2}])
r=call('POST','alert-rules',{'name':'Late '+n,'kind':'queue_overdue','scope':q,'threshold':1,'notify_to':['user:admin']}); print(r[0],str(r[1])[:300])
if r[0]!=200: print(call('GET','alerts/rules')[0],call('POST','alerts',{'name':'Late '+n,'kind':'queue_overdue','scope':q})[1])
t=time.time(); seen=[]
while time.time()-t<200:
    a=ok('GET','alerts?limit=50'); L=[x for x in a.get('alerts',a.get('items',[])) if n in json.dumps(x)]
    if len(L)!=len(seen): print(round(time.time()-t),'s',len(L),str(L[-1])[:300],flush=True); seen=L
    if time.time()-t>130 and L and not globals().get('D'): D=1; ok('POST',f'queues/{q}/items/purge',{'ids':[i['id'] for i in items(q)]}); print('items removed',flush=True)
    time.sleep(5)
print('alerts at the end',len(seen),[(x.get('status'),x.get('state'),x.get('cleared')) for x in L])
