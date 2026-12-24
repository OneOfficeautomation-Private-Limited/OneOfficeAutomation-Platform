from rec import *; import base64,io,datetime
import openpyxl
w=openpyxl.Workbook(); s=w.active; s.title='Orders'; s.append(['reference','date','moment','clock','amount','name','sum'])
s.append(['X1',datetime.date(2027,1,31),datetime.datetime(2027,1,31,14,30),datetime.time(8,5),12.5,'請求 Müller','=E2*2']); s.append([None]*7); s.append(['X2',None,None,None,7,'b','=E4*2'])
def go(b,sheet=None):
    q,_=queue('Q xl',agent=None); r=call('POST',f'queues/{q}/items/xlsx',{'file':b,'sheet':sheet}); return r[0],r[1].get('added') if r[0]==200 else r[1]['error']['message'],[i['data'] for i in items(q)]
b=io.BytesIO(); w.save(b); e=base64.b64encode(b.getvalue()).decode(); print(ascii(go(e))); print(go(e,'Nope')); print(go('bm90IGV4Y2Vs')); print(go(''))
