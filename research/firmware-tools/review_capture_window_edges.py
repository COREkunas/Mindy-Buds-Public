"""Resolve seeded stress's exact-duration oracle without changing firmware/gates.
The original JSON/log is preserved. Independent event counts predict the 5ms
shorter local channel when its final callback begins after the wall-clock cap.
Boundary cases are rerun using the actual candidate to validate that explanation.
"""
import hashlib,json,math
from simulate_compact_transport import ROOT,replay,traces,PROFILES

def expected(phase):
    # Input event source: 120 frames / 16 kHz, limited to 80000 frames total.
    return sum(min(120,80000-at)//2 for at in range(0,80000,120) if math.floor((at/16+phase)*16)//16<5000)

def main():
    all_traces=traces();worst=max(all_traces,key=lambda x:x['delays_ms'][-1])
    for profile in ('R012','R013'):
        folder=ROOT/'call-audio'/profile.lower();raw=folder/'seeded-radio-stress.json';original=json.loads(raw.read_text());assert original['completed']==120
        reviewed=[]
        for c in original['results']:
            expected_counts=[expected(c['audio_phase_ms']),expected(0)]
            ok=all(x['received']==expected_counts[i] and x['cursor']==expected_counts[i] and x['dropped']==0 for i,x in enumerate(c['channels']))
            reviewed.append(dict(case=c['case'],phase_ms=c['audio_phase_ms'],expected=expected_counts,received=[x['received'] for x in c['channels']],
                                 dropped=[x['dropped'] for x in c['channels']],no_loss_within_window=ok,exact_5s_both=c['full_no_loss']))
        boundary=[];factor=PROFILES[profile]['probe_ms']/worst['delays_ms'][-1]*1.1
        for phase in (4.0,4.999,5.0,5.001,7.499):
            c=replay(profile,[worst],scale=factor,jitter=(0,10,20,30),fail_at=16,phase_ms=phase)
            counts=[expected(phase),expected(0)];ok=all(x['received']==counts[i] and x['dropped']==0 for i,x in enumerate(c['channels']))
            assert ok;c['oracle_passed']=ok;boundary.append(c)
        result=dict(profile=profile,original_report_sha256=hashlib.sha256(raw.read_bytes()).hexdigest(),original_report=str(raw),
            original_exact_duration_assertion_failed=True,explanation='Global 5000ms wall-clock limit excludes final 80-input-sample callback if local phase >=5ms. Exactly 40 output samples (5ms) less; no dropped samples or internal gaps.',
            firmware_and_gate_unchanged=True,reviewed_cases=reviewed,boundary_replays=boundary,
            all_in_window_samples_delivered=all(c['no_loss_within_window'] for c in reviewed),hardware_tested=False)
        (folder/'seeded-radio-reviewed.json').write_text(json.dumps(result,indent=2)+'\n')
        assert result['all_in_window_samples_delivered'];print(profile,'120 scenarios + 5 boundary cases verified; shorter edge cases',sum(not c['exact_5s_both'] for c in reviewed),flush=True)

if __name__=='__main__':main()
