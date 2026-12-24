import sys,os,json,time,subprocess,threading,socket
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from tapi import call
S=os.environ['QUEUE_TEST_HOME']   # a work folder that holds ut-app/ (a built copy of the product)
APP=S+'/ut-app/bin/ooa.bat'; HOME=S+'/q'
def ok(m,p,b=None,**k):
    c,d=call(m,p,b,**k)
    if c!=200: raise SystemExit(f'{m} {p}: {c} {d}')
    return d
