"""Q4: lines cut. a: 70 s while the item finishes -> done once. b: 135 s, longer than the 2 minutes the server waits -> goes to another machine, and the first one is stopped."""
from rec import *
recorder(); q,n=queue('Q4',max_attempts=3); add(q,[{'ref':'a','mode':'ok','secs':20},{'ref':'b','mode':'ok','secs':190}]); ok('POST',f'queues/{q}/start',{})
t=time.time()
while len([e for e in EV if e[1]=='start'])<2 and time.time()-t<40: time.sleep(.3)
ds={v:k for k,v in pool()[1].items()}; w={i['data']['ref']:ds[i['device_id']] for i in items(q)}; print(w); T=HOME+'/cut'; k=time.time()
for r in 'ab': open(T+w[r][1],'w').close()
print('cut'); time.sleep(70); os.remove(T+w['a'][1]); time.sleep(65); os.remove(T+w['b'][1]); time.sleep(25)
print('25 s after the line is back'); 
for r in ok('GET','runs?limit=6')['runs']: print(r['device_name'],r['status'],r['started'][11:19],(r['finished'] or '')[11:19],str(r.get('error'))[:110])
c=wait(q,190); print(c,round(time.time()-k)); print([(x['data']['ref'],x['status'],x['attempts'],ds.get(x['device_id'])) for x in items(q)]); print([(round(e[0]-k),e[1],e[2]) for e in EV])
print(subprocess.run(['tail','-8',f'{S}/q/m{w["b"][1]}/out.log'],capture_output=True,text=True).stdout)
