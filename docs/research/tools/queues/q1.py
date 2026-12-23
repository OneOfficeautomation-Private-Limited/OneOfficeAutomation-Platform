from rec import *; from collections import Counter
N=int(sys.argv[1]); recorder(); q,n=queue('Q1'); t=time.time()
for i in range(0,N,500): add(q,[{'ref':f'r{j}','mode':'ok','secs':0} for j in range(i,min(N,i+500))])
print('added in',round(time.time()-t,1)); t=time.time(); ok('POST',f'queues/{q}/start',{})
c=wait(q,int(sys.argv[2])); el=time.time()-t; print(c,round(el),'s')
st=Counter(e[2] for e in EV if e[1]=='start'); en=Counter(e[2] for e in EV if e[1]=='end')
print('started',len(st),'twice',[r for r,k in st.items() if k>1][:5],'ended',len(en))
print('per machine',Counter(i.get('device') or i.get('device_name') or i.get('device_id') for i in items(q)))
S0=[e for e in EV if e[1]=='start']; print('items/min',round(60*len(en)/el,1)); print({k:v for k,v in items(q)[0].items() if k not in('data',)})
