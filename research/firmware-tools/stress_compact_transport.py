"""Seeded additional latency/phase/native-rejection tests, actual candidate ARM.
Samples gate-bound arrival histories; does not model arbitrary RF outages or a
full RTOS. A loss is reported, never hidden by changing the candidate's gate.
"""
import argparse,json,random
from simulate_compact_transport import replay,traces,PROFILES,ROOT

def main():
    p=argparse.ArgumentParser();p.add_argument('profile',choices=['R012','R013','R015']);p.add_argument('--cases',type=int,default=120);args=p.parse_args()
    rng=random.Random(20261112);measured=traces();gate=PROFILES[args.profile]['probe_ms'];cases=[]
    report=dict(profile=args.profile,seed=20261112,cases_requested=args.cases,hardware_tested=False,results=cases,
                scope='Gate-bound synthetic variations of measured per-frame timings +0..30ms host jitter, one native send rejection, audio phase 0..7.499ms')
    path=ROOT/'call-audio'/args.profile.lower()/'seeded-radio-stress.json'
    for i in range(args.cases):
        chosen=[]
        for j in range(30):
            base=rng.choice(measured);factor=gate/base['delays_ms'][-1]*rng.uniform(.72,1.10)
            chosen.append(dict(name=f'SYNTHETIC_{i}_{j}_{base["name"]}',delays_ms=[x*factor for x in base['delays_ms']]))
        failure=None if i%5==0 else rng.randrange(1,100)
        result=replay(args.profile,chosen,jitter=[rng.randrange(31) for _ in range(30)],fail_at=failure,phase_ms=rng.uniform(0,7.499))
        result['case']=i;result['window_no_loss']=all(c['received']==c['expected_in_window'] and c['dropped']==0 for c in result['channels']);cases.append(result)
        if i%10==0 or not result['window_no_loss']:print(args.profile,i,'no_loss',result['window_no_loss'],'end',round(result['complete_ms'],1),flush=True)
        report['completed']=len(cases);report['all_no_loss']=all(c['window_no_loss'] for c in cases)
        path.write_text(json.dumps(report,indent=2)+'\n')
    assert report['all_no_loss'],'Seeded stress found a loss; retain evidence and review'

if __name__=='__main__':main()
