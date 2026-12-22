// R015 stereo PCM16. Keep source timing and avoid boosting near-silence.
const fs = require('node:fs'), path = require('node:path');
const dir = process.argv[2];
const src = fs.readFileSync(path.join(dir,fs.existsSync(path.join(dir,'call.wav'))?'call.wav':'call-partial.wav'));
if (src.toString('ascii', 0, 4) !== 'RIFF' || src.toString('ascii',36,40) !== 'data' ||
    src.readUInt16LE(20)!==1 || src.readUInt16LE(22)!==2 || src.readUInt32LE(24)!==16000 ||
    src.readUInt16LE(34)!==16 || src.readUInt32LE(40)!==src.length-44 || (src.length-44)%4)
  throw Error('Expected standard 16 kHz PCM16 stereo WAV');
const n = (src.length-44)/4;
const [local,remote] = [0,1].map(side=>{
  const samples = Float64Array.from({length:n}, (_,i)=>src.readInt16LE(44+4*i+2*side));
  const peak = samples.reduce((p,x)=>Math.max(p,Math.abs(x)),0);
  const rms = Math.sqrt(samples.reduce((s,x)=>s+x*x,0)/n);
  const gain = rms<60 ? 1 : Math.min(8, 25500/peak, 4500/rms);
  console.log(side?'Remote':'Local', {peak,rms,gain});
  return samples.map(x=>x*gain);
});
const gap=8000;
const out=Buffer.alloc(44+2*(3*n+2*gap));
src.copy(out,0,0,44);
out.writeUInt32LE(out.length-8,4);
out.writeUInt16LE(1,22);
out.writeUInt32LE(32000,28);
out.writeUInt16LE(2,32);
out.writeUInt32LE(out.length-44,40);
for(let i=0;i<n;i++){
  out.writeInt16LE(Math.round((local[i]+remote[i])/2),44+2*i);
  out.writeInt16LE(Math.round(local[i]),44+2*(n+gap+i));
  out.writeInt16LE(Math.round(remote[i]),44+2*(2*n+2*gap+i));
}
fs.writeFileSync(path.join(dir,'listening-review.wav'),out);
const mix = Buffer.from(out.subarray(0,44+2*n));
mix.writeUInt32LE(mix.length-8,4);
mix.writeUInt32LE(mix.length-44,40);
fs.writeFileSync(path.join(dir,'conversation.wav'),mix);
