"""Q3b: a runner crashes mid-item and is started again within seconds."""
from rec import *; from run import kill,start; from collections import Counter
recorder(); q,n=queue('Q3b',max_attempts=3); add(q,[{'ref':f'k{j}','mode':'ok','secs':8} for j in range(4)]); ok('POST',f'queues/{q}/start',{})
t=time.time()
while len([e for e in EV if e[1]=='start'])<4 and time.time()-t<40: time.sleep(.3)
ds={v:k for k,v in pool()[1].items()}; i=[x for x in items(q) if x['status']=='in_progress'][0]; v=ds[i['device_id']]; ref=i['data']['ref']
print('killing and restarting',v,'with',ref); kill(int(v[1])); start(int(v[1])); k=time.time(); c=wait(q,70); print(c,round(time.time()-k),'s')
print([(x['data']['ref'],x['status'],x['attempts'],ds.get(x['device_id'])) for x in items(q)],[(round(e[0]-k),e[1]) for e in EV if e[2]==ref])
