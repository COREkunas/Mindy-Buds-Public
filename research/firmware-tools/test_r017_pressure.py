"""Compare the two compiled images with identical synthetic polling stalls."""
import json, math
from test_call_audio_compact import Machine, packets, append, ROOT

folder=ROOT/'call-audio/r017'
def run(profile):
    m=Machine(profile)
    m.word(0x200554a0,16000)
    m.word(0x200554b4,16000)
    assert m.start(seconds=255)[2]==0
    data=bytearray()
    ack=0
    tones=[[int(9000*math.sin(2*math.pi*j*f/16000)) for j in range(120)] for f in (400,800)]
    # 7.5 ms audio callbacks. The stalls are constructed, not measured.
    # Each starts soon before a block is ready, leaving a partially filled slot.
    stalls=[(220,1110),(2020,2900),(3800,4660),(5600,6500)]
    last=0
    for i in range(960):
        m.tick=(0xffff0000+i*120)&0xffffffff
        for d in (0,1):m.capture(d,tones[d])
        now=(i+1)*7.5
        if now-last>=45 and not any(a<now<b for a,b in stalls):
            batch=m.batch(ack)
            assert not batch[-1][14]&1
            ack=append(batch,data,ack)
            last=now
    for _ in range(10):
        batch=m.batch(ack,True)
        ack=append(batch,data,ack)
        if batch[-1][14]&2:break
    assert batch[-1][14]==7 and m.batch(ack)[0][14]==7
    rows=packets(data,profile)
    assert all(not r['flags'] for r in rows)
    stats=[]
    for d in (0,1):
        channel=[r for r in rows if r['direction']==d]
        end=channel[-1]
        received=sum(r['count'] for r in channel)
        assert end['kind']==2 and end['index']==57600 and received+end['lost']==57600
        stats.append(dict(received=received,dropped=end['lost']))
    (folder/(profile+'-pressure.bca')).write_bytes(data)
    return stats

before,after=run('R016'),run('R017')
print(before,after)
assert all(c['dropped']>0 for c in before)
assert all(c['dropped']==0 for c in after)
(folder/'pressure.json').write_text(json.dumps(dict(R016=before,R017=after,modeled=True),indent=2))
