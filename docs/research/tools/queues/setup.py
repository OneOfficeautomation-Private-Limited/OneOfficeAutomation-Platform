from qlib import *
os.makedirs(HOME,exist_ok=True)
for n in range(1,5):
    cfg=f'{HOME}/m{n}/agent.json'
    if os.path.exists(cfg): continue
    os.makedirs(os.path.dirname(cfg),exist_ok=True)
    key=ok('POST','devices/registration-key',{'hours':24})['key']
    p=subprocess.run([APP,'agent','register','--url',f'http://127.0.0.1:{9000+n}','--key',key,'--name',f'M{n}','--config',cfg,'--proxy','none'],capture_output=True,text=True)
    print(n,p.returncode,(p.stdout+p.stderr).replace(key,'<key>')[-300:])
