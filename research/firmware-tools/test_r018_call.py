"""Exercise the actual R018 binary in Unicorn with modeled audio and elapsed time."""
from test_call_audio_compact import Machine, packets, append, ROOT
import math, json, hashlib

m = Machine('R018')
m.word(0x200554a0,16000)
m.word(0x200554b4,16000)
assert m.start(seconds=255)[2] == 0
data, ack = bytearray(), 0
tones = [[int(9000*math.sin(2*math.pi*i*f/16000)) for i in range(120)]
         for f in (400,800)]
for i in range(4800):
    m.tick=(0xffff0000+i*120)&0xffffffff
    for d in (0,1):
        m.capture(d,tones[d])
    if i%40 == 39:
        batch=m.batch(ack)
        ack=append(batch,data,ack)
        assert not batch[-1][14]&1
for _ in range(10):
    batch=m.batch(ack,True)
    ack=append(batch,data,ack)
    if batch[-1][14]&2: break
assert batch[-1][14]==7 and m.batch(ack)[0][14]==7
rows=packets(data,'R018')
for d in (0,1):
    cursor=0
    channel=[r for r in rows if r['direction']==d]
    for i,r in enumerate(channel):
        assert r['index']==cursor and r['sequence']==i and not r['lost'] and not r['flags']
        cursor+=r['count']
    assert cursor==36*8000 and channel[-1]['kind']==2
folder=ROOT/'call-audio/r018'
(folder/'continuous.bca').write_bytes(data)
assert m.start(seconds=255)[2]==0
m.advance(1100)
assert m.batch(0)[-1][14]==7
result=dict(seconds=36,samples_per_channel=cursor,missing=0,watchdog=True,
            radio='modeled',capture_sha256=hashlib.sha256(data).hexdigest())
(folder/'continuous-test.json').write_text(json.dumps(result,indent=2))
print(result)
