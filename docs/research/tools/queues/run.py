"""Starts, kills and stops the four runners (by the ids of the processes started here)."""
from qlib import *
def pids(): 
    try: return json.load(open(HOME+'/pids.json'))
    except Exception: return {}
def start(n):
    ws=f'{HOME}/m{n}/ws'; os.makedirs(ws,exist_ok=True)
    p=subprocess.Popen([APP,'agent','start','--config',f'{HOME}/m{n}/agent.json','--workspace',ws],stdout=open(f'{HOME}/m{n}/out.log','ab'),stderr=subprocess.STDOUT,creationflags=0x08000200)
    d=pids(); d[str(n)]=p.pid; json.dump(d,open(HOME+'/pids.json','w')); return p.pid
def kill(n):   # the runner and its workers at once, as when a machine loses power; only processes of this test folder
    ps="Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | ? { $_.CommandLine -match 'scratchpad.q.m%d(\\W|$)' } | %% { Stop-Process -Id $_.ProcessId -Force; $_.ProcessId }" % n
    print(subprocess.run(['powershell','-NoProfile','-c',ps],capture_output=True,text=True).stdout.split())
if __name__=='__main__':
    for n in sys.argv[2:]: print(n,globals()[sys.argv[1]](int(n)))
