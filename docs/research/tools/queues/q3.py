"""Q3: the machine of a running item loses power; the item must go on on another machine, once."""
from rec import *; from run import kill,start; from collections import Counter
recorder(); q,n=queue('Q3',max_attempts=3); add(q,[{'ref':f'k{j}','mode':'ok','secs':14} for j in range(4)]); ok('POST',f'queues/{q}/start',{})
t=time.time()
while len([e for e in EV if e[1]=='start'])<4 and time.time()-t<40: time.sleep(.3)
it=[i for i in items(q) if i['status']=='in_progress']; ds={v:k for k,v in pool()[1].items()}; v=ds[it[0]['device_id']]; ref=it[0]['data']['ref']
print('killing',v,'with',ref); kill(int(v[1])); k=time.time()
c=wait(q,150); print(c,round(time.time()-k),'s after the kill')
print([(i['data']['ref'],i['status'],i['attempts'],ds.get(i['device_id']),(i.get('error') or '')[:60]) for i in items(q)])
print(Counter((e[1],e[2]) for e in EV)); print([(round(e[0]-k),e[1]) for e in EV if e[2]==ref]); print(start(int(v[1])))
