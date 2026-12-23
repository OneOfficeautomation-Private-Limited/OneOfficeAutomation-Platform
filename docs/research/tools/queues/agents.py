import sys,os; sys.path.insert(0,os.environ['UT_TOOLS'])
from flowlib import Flow
from qlib import *
from lang import st
WS=S+'/e2e/ws/Queue tests'; os.makedirs(WS,exist_ok=True)
def tell(f,what): f.act('ooa.rest/request',desc='Tell the recorder: '+what,url='http://127.0.0.1:9100/'+what,method='GET',query={'ref':'$ref$','run':'$sys.runId$' if 0 else '$rid$'},timeout_seconds=20,fail_on_error=False)
f=Flow('q_worker','Q Worker','Handles one work item: waits, succeeds or fails as the item says, and tells the recorder.')
f.var('work_item','Dictionary','input',{}); f.var('work_item_id','String','input','')
f.var('ref','String','local',''); f.var('mode','String','local',''); f.var('secs','Number','local',0); f.var('rid','String','local',''); f.var('answer','String','output','')
f.expr('ref','$work_item.ref'); f.expr('mode','$work_item.mode'); f.expr('secs','$work_item.secs'); f.set('rid','$work_item_id$')
tell(f,'start')
with f.if_({'op':'gt','left':'$secs$','right':0}): f.act('core/delay',seconds='$secs$')
with f.if_({'op':'eq','left':'$mode$','right':'system'}): f.act('core/throw',code='QTEST.SYSTEM',message='The other system is down')
with f.if_({'op':'eq','left':'$mode$','right':'business'}): f.act('core/throw',code='BUSINESS.NOT_ALLOWED',message='The amount is over the limit')
tell(f,'end'); f.set('answer','done ${ref}')
g=Flow('q_taker','Q Taker','Takes items itself from a queue with the Work queue commands until it is empty.')
g.var('queue','String','input',''); g.var('n','Number','output',0); g.var('found','Boolean','local',True); g.var('secs','Number','local',0); g.var('ref','String','local',''); g.var('rid','String','local',''); g.var('d','Dictionary','local',{})
with g.loop('Until the queue is empty',iterator='while',condition={'op':'eq','left':'$found$','right':True}):
    g.act('ooa.workload/get_next',queue='$queue$',central=True,out={'found':'found','item_id':'rid','data':'d'})
    with g.if_({'op':'eq','left':'$found$','right':True}):
        g.expr('ref','$d.ref'); g.expr('secs','$d.secs'); tell(g,'start')
        with g.if_({'op':'gt','left':'$secs$','right':0}): g.act('core/delay',seconds='$secs$')
        tell(g,'end')
        g.act('ooa.workload/complete',queue='$queue$',item_id='$rid$',central=True,result={'by':'taker'}); g.expr('n','$n + 1')
for x in (f,g):
    open(f'{WS}/{x.name}.flow.json','w',encoding='utf-8').write(x.to_json())
    p='Queue tests/'+x.name+'.flow.json'; print(x.name,st('POST','cr/checkin',{'local':p,'comment':'queue test '+str(int(time.time())),'production':True}))
