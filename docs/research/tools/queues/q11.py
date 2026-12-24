"""Q11-Q13: maintenance, a machine leaving the pool while it works, deleting a pool in use, export/import, encryption, a person's edit at the same time."""
from rec import *; recorder(); P,ds=pool(); nm={v:k for k,v in ds.items()}
def chk(n,ok_,why=''): print('OK ' if ok_ else 'BAD',n,'' if ok_ else why,flush=True)
allm=[ds[f'M{i}'] for i in range(1,5)]
p=lambda l:ok('PUT','pools/'+P,{'name':'Q pool','devices':l})
q,n=queue('Q11'); add(q,[{'ref':f'm{j}','mode':'ok','secs':6} for j in range(12)])
print('maintenance',call('POST','devices/maintenance',{'ids':[ds['M1']],'mode':'drain'}))
ok('POST',f'queues/{q}/start',{}); t=time.time()
while len([e for e in EV if e[1]=='start'])<3 and time.time()-t<30: time.sleep(.2)
busy=[i for i in items(q) if i['status']=='in_progress' and nm[i['device_id']]=='M2']; p([ds['M1'],ds['M3'],ds['M4']]); out=time.time()
c=wait(q,70); print(c,round(time.time()-t)); w={}
for i in items(q): w.setdefault(nm.get(i['device_id']),[]).append(i['data']['ref'])
print('  ',w); chk('a machine in maintenance gets no item','M1' not in w,w); chk('the item under way on the removed machine is finished',all(i['status']=='success' for i in items(q))); chk('and it gets no more',len(w.get('M2',[]))<=1 or not busy,w)
print('  delete the pool in use:',call('DELETE','pools/'+P)[0:2]); print('  pool there:',[x['name'] for x in ok('GET','pools')['pools']])
call('POST','devices/maintenance',{'ids':[ds['M1']],'mode':None}) ; print('  end maintenance',call('POST','devices/maintenance',{'ids':[ds['M1']],'mode':'off'}))
if any(x['id']==P for x in ok('GET','pools')['pools']): p(allm)
e,en=queue('Q12 secret',agent=None,encrypt_data=True,sla_minutes=5,retry_delay_seconds=9); add(e,[{'iban':'TEST 請求','_reference':'A','_priority':3,'_tags':['x']}])
x=ok('GET',f'queues/{e}/export?items=true'); print('  export',json.dumps(x,ensure_ascii=True)[:420])
r=call('POST','queues/import',{'definition':x,'name':en+' copy'}); print('  import',r); i2=r[1].get('id') or r[1].get('queue_id')
A=items(e)[0]; B=items(i2)[0]; chk('the copy has the same item',(A['data'],A['priority'],A['reference'],A['tags'])==(B['data'],B['priority'],B['reference'],B['tags']),(A,B)); g=ok('GET','queues/'+i2); chk('and settings',g['encrypt_data'] and g['sla_minutes']==5 and g['retry_delay_seconds']==9,g)
