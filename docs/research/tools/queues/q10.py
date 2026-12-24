"""Q10: agents take items themselves on 4 machines; one machine dies mid-item. Then a pool changed while it works and a machine in maintenance."""
from rec import *; from run import kill,start; from collections import Counter
recorder(); P,ds=pool(); q,n=queue('Q10',agent=None,max_attempts=3)
add(q,[{'ref':f't{j}','secs':0} for j in range(60)]+[{'ref':'slow','secs':25,'_priority':9}])
rs=[ok('POST','runs',{'bot_path':'Queue tests/Q Taker.flow.json','device_id':ds[f'M{i}'],'inputs':{'queue':n}}) for i in range(1,5)]
t=time.time()
while not any(e[2]=='slow' for e in EV) and time.time()-t<30: time.sleep(.2)
i=[x for x in items(q) if x['data']['ref']=='slow'][0]; print('slow',i['status'],i['run_id'],i['device_id']); nm={v:k for k,v in ds.items()}
v=nm.get(i['device_id']) or [r for r in ok('GET','runs?limit=10')['runs'] if r['id']==i['run_id']][0]['device_name']; time.sleep(3); kill(int(v[1])); start(int(v[1])); k=time.time(); print('killed',v)
c=wait(q,40,lambda c:not c['new']+c['in_progress']); print(c,round(time.time()-k)); st=Counter(e[2] for e in EV if e[1]=='end'); print('done',len(st),'twice',[a for a,b in st.items() if b>1])
i=[x for x in items(q) if x['data']['ref']=='slow'][0]; print('slow now',i['status'],i['attempts'],i.get('error'))
for r in rs: x=ok('GET','runs/'+(r.get('run_id') or r['id'])); print(x['device_name'],x['status'],x.get('outputs'),str(x.get('error'))[:120])
