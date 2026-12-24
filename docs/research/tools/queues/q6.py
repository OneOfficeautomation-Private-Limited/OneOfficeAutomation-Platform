"""Q6-Q9: order, priority, deadline, limits, hours, stop, retries, dead letter, stopping a run, taking items off hold."""
from rec import *; recorder(); from datetime import datetime,timedelta,timezone
iso=lambda s:(datetime.now(timezone.utc)+timedelta(seconds=s)).strftime('%Y-%m-%dT%H:%M:%SZ')
R=[]
def chk(n,ok_,why=''): print('OK ' if ok_ else 'BAD',n,'' if ok_ else why,flush=True)
def started(p): return [e[2] for e in EV if e[1]=='start' and e[2].startswith(p)]
dl,_=queue('Q dead',agent=None); a,_=queue('Q6 order',max_runners=1); b,_=queue('Q7 retry',max_attempts=3,retry_delay_seconds=6,retry_doubling=True,dead_letter_queue=dl)
c,_=queue('Q8 hours',window_from=(datetime.now()+timedelta(hours=3)).strftime('%H:%M'),window_to=(datetime.now()+timedelta(hours=4)).strftime('%H:%M'),time_zone='Asia/Kolkata'); d,_=queue('Q9 stop')
f=lambda r,m='ok',s=0,**k:{'ref':r,'mode':m,'secs':s,**{'_'+x:y for x,y in k.items()}}
add(a,[f('o1'),f('o2'),f('o3',priority=5),f('o4',priority=9),f('o5',deadline=iso(1200)),f('o6')])
add(b,[f('fail','system'),f('good')]); add(c,[f('late')]); add(d,[f('stopme','ok',40),f('held')])
h=[i for i in items(d) if i['data']['ref']=='held'][0]['id']; ok('POST',f'queues/{d}/items/defer',{'ids':[h],'until':iso(45)})
t0=time.time(); [ok('POST',f'queues/{q}/start',{}) for q in (a,b,c,d)]
mx=0
while time.time()-t0<75:
    mx=max(mx,counts(a)['in_progress'])
    s=[i for i in items(d) if i['data']['ref']=='stopme'][0]
    if s['status']=='in_progress' and started('stopme') and 'S' not in R: ok('POST',f"runs/{s['run_id']}/stop",{}); R.append('S')
    ca,cb=counts(a),counts(b)
    if ca['success']==6 and cb['success']==1 and not cb['new']+cb['retry']+cb['in_progress'] and started('held'): break
    time.sleep(1)
chk('order: deadline near, priority, then as added',started('o')==['o5','o4','o3','o1','o2','o6'],started('o')); chk('at most 1 runner',mx==1,mx)
tf=[round(e[0]-t0) for e in EV if e[2]=='fail' and e[1]=='start']; chk('failing item tried 3 times',len(tf)==3,tf); print('    tries at',tf)
x=[i for i in items(dl)]; chk('then in the dead-letter queue',len(x)==1 and x[0]['status']=='failed' and x[0]['attempts']==3,x)
chk('closed hours start nothing',not started('late')); S=[i for i in items(d) if i['data']['ref']=='stopme'][0]; chk('a stopped run is not tried again',S['status']=='failed' and S['attempts']==1,S)
th=[e[0]-t0 for e in EV if e[2]=='held']; chk('a held item waits for its time',bool(th) and th[0]>=43,th); print('   ',round(time.time()-t0),'s')
n=ok('GET',f"queues/{b}/items/{[i for i in items(b)][0]['id']}/history"); print('    history',json.dumps(n)[:400])
ok('POST',f'queues/{dl}/items/retry',{'ids':[x[0]['id']]}) if x else 0; print('    dead letter retried:',counts(dl))
