"""Q5: One CommandCenter is restarted while items are being worked on."""
from rec import *
recorder(); q,n=queue('Q5',max_attempts=3); add(q,[{'ref':f's{j}','mode':'ok','secs':35} for j in range(4)]+[{'ref':'after','mode':'ok','secs':0}]); ok('POST',f'queues/{q}/start',{})
t=time.time()
while len([e for e in EV if e[1]=='start'])<4 and time.time()-t<40: time.sleep(.3)
k=time.time(); print('READY',flush=True); time.sleep(60)
while time.time()-k<200:
    try: c=counts(q)
    except BaseException: time.sleep(2); continue
    if not(c['new']+c['in_progress']+c['retry']): break
    time.sleep(2)
print(c,round(time.time()-k)); print([(x['data']['ref'],x['status'],x['attempts']) for x in items(q)]); print([(round(e[0]-k),e[1],e[2]) for e in EV])
