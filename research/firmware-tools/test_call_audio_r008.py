"""Execute R008 at its candidate flash addresses with the real stock heap/RX.
Radio, timer ROM, mutex and TX ramp are mocked. This is NOT a device test.
"""
import json,struct,unittest,sys,math
from build_call_audio_r008 import ROOT,OUT,build
sys.path.insert(0,str(ROOT/'tools/pydeps'))
from unicorn import Uc,UC_ARCH_ARM,UC_MODE_THUMB,UC_MODE_MCLASS,UC_HOOK_CODE
from unicorn.arm_const import *
from test_call_audio_core import decode
class Machine:
 def __init__(self,heap_size=0x7800,out=OUT):
  self.u=Uc(UC_ARCH_ARM,UC_MODE_THUMB|UC_MODE_MCLASS);self.u.mem_map(0x10020000,0x8a0000)
  m=json.loads((out/'manifest.json').read_text());self.u.mem_write(0x10020000,(out/m['output_name']).read_bytes()[28:-4])
  self.u.mem_map(0x20000000,0x200000);self.u.mem_map(0x11000000,0x1000)
  self.symbols=json.loads((out/'symbols.json').read_text());self.tick=0xffff0000;self.responses=[];self.forwarded=0;self.locked=False;self.alloc_calls=0;self.send_result=0
  self.code_hook=self.u.hook_add(UC_HOOK_CODE,self.hook)
  h=self.call(0x1018ddd4,0x200cad3c,heap_size);self.word(0x200cad38,h)
  self.word(0x200554a0,16000);self.word(0x200554b4,16000);self.word(0x200554b0,0x20010000);self.u.mem_write(0x2005549c,b'\1')
  self.word(0x20037a80+2*0x74+0x28,16);self.word(0x20037a80+2*0x74+0x34,1)
 def word(self,at,n):self.u.mem_write(at,struct.pack('<I',n&0xffffffff))
 def get(self,at):return struct.unpack('<I',self.u.mem_read(at,4))[0]
 def hook(self,u,at,size,_):
  ret=0
  if at==0x1033e3d8:ret=self.tick
  elif at==0x1033dce8:ret=u.reg_read(UC_ARM_REG_R0)//16 # MOCK 16 kHz conversion
  elif at==0x10055718:pass
  elif at==0x1031f370:assert not self.locked;self.locked=True
  elif at==0x1031f3dc:assert self.locked;self.locked=False
  elif at==0x1018de50:self.alloc_calls+=1;assert self.locked;return # execute REAL allocator
  elif at==0x1021a844:
   r0=u.reg_read(UC_ARM_REG_R0);r1=u.reg_read(UC_ARM_REG_R1);n=u.reg_read(UC_ARM_REG_R2)
   msg=bytes(u.mem_read(r0,25));assert msg[:2]==b'\x44\0' and msg[12]==255;assert n<=960
   self.responses.append(bytes(u.mem_read(r1,n)));ret=self.send_result
  elif at==0x10216924:self.forwarded+=1;ret=77
  elif at==0x1008db8c:
   src=u.reg_read(UC_ARM_REG_R1);dst=u.reg_read(UC_ARM_REG_R2);n=u.reg_read(UC_ARM_REG_R3)
   u.mem_write(dst,bytes(u.mem_read(src,n)))
  elif at==0x10055dd0:raise AssertionError('Stock firmware fatal assertion')
  else:return
  u.reg_write(UC_ARM_REG_R0,ret&0xffffffff);u.reg_write(UC_ARM_REG_PC,u.reg_read(UC_ARM_REG_LR))
 def call(self,name,*args):
  u=self.u;sp=0x201ff000;u.reg_write(UC_ARM_REG_SP,sp);u.reg_write(UC_ARM_REG_LR,0x11000001)
  for r,v in zip([UC_ARM_REG_R0,UC_ARM_REG_R1,UC_ARM_REG_R2,UC_ARM_REG_R3],args):u.reg_write(r,v)
  for i,v in enumerate(args[4:]):self.word(sp+i*4,v)
  u.emu_start((self.symbols[name] if isinstance(name,str) else name)|1,0x11000000,count=2000000)
  assert u.reg_read(UC_ARM_REG_PC)==0x11000000,'Execution exceeded bound';assert u.reg_read(UC_ARM_REG_SP)==sp;assert u.reg_read(UC_ARM_REG_PRIMASK)==0
  return u.reg_read(UC_ARM_REG_R0)
 def request(self,prop,extra=b'',peer=b'ABCDEF'):
  p=struct.pack('<H',prop)+extra;self.u.mem_write(0x201f0000,p)
  msg=bytearray(28);struct.pack_into('<H2xIH',msg,0,0x44,0x201f0000,len(p));msg[10]=3;msg[14:20]=peer;self.u.mem_write(0x201f1000,bytes(msg))
  old=len(self.responses);self.call('bca_read_hook',0x201f1000);return self.responses[-1] if len(self.responses)>old else None
 def start(self,session=123,seconds=5):return self.request(0x7f31,struct.pack('<IBB',session,seconds,0xa5))
 def poll(self,ack,stop=False,peer=b'ABCDEF'):return self.request(0x7f33 if stop else 0x7f32,struct.pack('<II',123,ack),peer)
 def capture(self,d,values):
  p=0x201d0000;self.u.mem_write(p,struct.pack('<'+'h'*len(values),*values))
  if d==0:self.call('bca_tx_ramp_hook',3,p,p+0x2000,len(values)*2,1)
  else:self.call('bca_rx_expand_hook',p,p+0x2000,len(values))
 def advance(self,ms):self.tick=(self.tick+ms*16)&0xffffffff
def packets(stream):
 out=[];at=0
 while at<len(stream):
  n=48+struct.unpack_from('<H',stream,at+26)[0];out.append(decode(stream[at:at+n]));at+=n
 assert at==len(stream);return out
class Tests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):build()
 def test_capabilities_pass_through_and_real_heap(self):
  m=Machine();r=m.request(0x7f30);self.assertEqual(r[2],0);self.assertEqual(struct.unpack_from('<I',r,16)[0],0x38303052)
  m.request(0x200);self.assertEqual(m.forwarded,1);self.assertEqual(m.alloc_calls,0)
  before=m.get(m.get(0x200cad38)+8);self.assertEqual(m.start()[2],0);self.assertEqual(m.alloc_calls,1)
  after=m.get(m.get(0x200cad38)+8);self.assertGreaterEqual(after,12288);self.assertGreater(before,after)
  self.assertGreaterEqual(m.get(0x20052808),0x200cad3c);self.assertLess(m.get(0x20052808)+m.call('bca_context_bytes'),0x200d253c)
 def test_low_memory_does_not_call_asserting_allocator(self):
  m=Machine(0x4000);self.assertEqual(m.start()[2],3);self.assertEqual(m.alloc_calls,0);self.assertEqual(m.get(0x20052808),0);self.assertFalse(m.locked)
 def test_real_outer_property_dispatch_preserves_normal_calls(self):
  m=Machine();m.request(0x7f30);m.responses=[]
  m.call(0x10214694,0,0x201f1000);self.assertEqual(m.responses[-1][16:20],b'R008')
  m.request(0x200);m.call(0x10214694,0,0x201f1000);self.assertEqual(m.forwarded,2)
 def test_failed_native_send_keeps_retry_bytes(self):
  m=Machine();m.start();m.capture(0,[1]*240);m.capture(1,[2]*240);m.send_result=-4
  first=m.poll(0);m.advance(10);m.send_result=0;self.assertEqual(m.poll(0),first)
 def test_abandoned_session_can_be_replaced_after_lease(self):
  m=Machine();m.start();m.capture(0,[1]*240);m.poll(0)
  m.advance(1500);self.assertEqual(m.start(456)[2],2)
  m.advance(600);self.assertEqual(m.start(456)[2],0);self.assertEqual(m.alloc_calls,1)
 def test_unsupported_pcm_marks_fault_and_preserves_original_rx(self):
  m=Machine();m.start();m.word(0x200554b4,44100);m.capture(1,[1,2,3,4]);r=m.poll(0)
  rows=packets(r[16:]);self.assertEqual(rows[-1]['flags'],8);self.assertEqual(rows[-1]['kind'],2)
  self.assertEqual(struct.unpack('<4i',m.u.mem_read(0x201d2000,16)),(256,512,768,1024))
 def test_owner_length_and_session_checks(self):
  m=Machine();self.assertEqual(m.request(0x7f31,b'\0'*6)[2],1);self.assertEqual(m.get(0x20052808),0)
  m.start();self.assertEqual(m.start(222)[2],2);self.assertEqual(m.poll(0,peer=b'OTHER!')[2],4)
  self.assertEqual(m.poll(50)[2],5);self.assertEqual(m.poll(0)[2],0)
 def test_pcm_fragmentation_retry_ack_and_end(self):
  m=Machine();m.start();m.capture(0,list(range(240)));m.capture(1,[-i for i in range(240)])
  a=m.poll(0);self.assertEqual(len(a),960);self.assertEqual(m.poll(0),a)
  self.assertEqual(m.poll(33)[2],5)
  b=m.poll(1,True);self.assertEqual(b[14]&3,3)
  rows=packets(a[16:]+b[16:]);self.assertEqual(rows[0]['samples'],list(range(240)));self.assertEqual(rows[1]['samples'],[-i for i in range(240)])
  self.assertEqual([p['kind'] for p in rows],[1,1,2,2]);self.assertEqual(m.poll(2)[14]&3,3)
  self.assertEqual(m.start(456)[2],0);self.assertEqual(m.alloc_calls,1)
 def test_disconnected_poll_timeout_and_raw_clock_wrap(self):
  m=Machine();m.start();m.advance(900);m.poll(0);m.advance(200);m.capture(0,[7]*120)
  r=m.poll(0);rows=packets(r[16:]);self.assertEqual(rows[0]['tick'],1100000)
  m.advance(1001);m.capture(1,[9]*120);r=m.poll(1);rows=packets(r[16:]);self.assertTrue(all(x['kind']==2 for x in rows));self.assertEqual(r[14]&3,3)
 def test_time_limit_and_deterministic_stereo_fixture(self):
  m=Machine();m.start(seconds=2);ack=0;stream=bytearray()
  for at in range(0,32000,240):
   m.tick=(0xffff0000+(at*16000//16000))&0xffffffff
   for d,f in [(0,440),(1,880)]:m.capture(d,[int(10000*math.sin(2*math.pi*f*(at+i)/16000)) for i in range(min(240,32000-at))])
   for _ in range(2):
    r=m.poll(ack);stream+=r[16:];ack=struct.unpack_from('<I',r,8)[0]
  m.advance(30)
  for _ in range(8):
   r=m.poll(ack);stream+=r[16:];ack=struct.unpack_from('<I',r,8)[0]
   if r[14]&2:break
  rows=packets(stream);self.assertEqual(sum(p['count'] for p in rows),64000);self.assertEqual(sum(p['kind']==2 for p in rows),2)
  (OUT/'synthetic-native-path.bca').write_bytes(stream)
  (OUT/'test-replies.json').write_text(json.dumps(dict(note='SYNTHETIC, timer/radio/mutex/TX mocked, actual compiled R008 + stock RX and heap',context_bytes=m.call('bca_context_bytes'),state_bytes=m.call('bca_state_bytes')),indent=2)+'\n')
if __name__=='__main__':
 r=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
 (OUT/'verification.json').write_text(json.dumps(dict(passed=r.wasSuccessful(),tests=r.testsRun,failures=len(r.failures),errors=len(r.errors),device_accessed=False,real_allocator_and_rx_executed=True,radio_timer_tx_and_mutex_mocked=True),indent=2)+'\n');sys.exit(not r.wasSuccessful())
