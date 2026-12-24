"""One line per runner: 9001..9004 -> 8798. While the file cut<N> exists the line is dead (connections dropped, none accepted)."""
import asyncio,os
D=os.path.dirname(os.path.abspath(__file__))
def cut(n): return os.path.exists(f'{D}/cut{n}')
async def pipe(n,r,w):
    try:
        while True:
            t=asyncio.create_task(r.read(65536))
            while not t.done():
                await asyncio.wait({t},timeout=.3)
                if cut(n): t.cancel(); return
            b=t.result()
            if not b: return
            w.write(b); await w.drain()
    except Exception: pass
    finally:
        try: w.close()
        except Exception: pass
def handler(n):
    async def h(r,w):
        if cut(n): w.transport.abort(); return
        try: r2,w2=await asyncio.open_connection('127.0.0.1',8798)
        except Exception: w.transport.abort(); return
        await asyncio.gather(pipe(n,r,w2),pipe(n,r2,w))
    return h
async def main():
    for n in range(1,5): await asyncio.start_server(handler(n),'127.0.0.1',9000+n)
    await asyncio.Event().wait()
asyncio.run(main())
