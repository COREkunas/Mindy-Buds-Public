package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

public final class CoreTests {
    interface Action { void run() throws Exception; }
    static int passed;
    static File root;
    static void test(String name, Action test) throws Exception { test.run(); passed++; System.out.println("PASS " + name); }
    static void check(boolean value) { if (!value) throw new AssertionError("Condition failed"); }
    static void rejects(Action action) throws Exception { boolean failed = false; try { action.run(); } catch (Exception expected) { failed = true; } check(failed); }
    static File wav(String name, int hz, int channels, int frames, double frequency) throws Exception {
        File f = new File(root, name + ".wav");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f))) {
            Wav.header(out, (long) frames * 2 * channels, hz, channels);
            for (int i = 0; i < frames; i++) for (int c = 0; c < channels; c++) {
                int sample = (int) (12000 * Math.sin(2 * Math.PI * frequency * i / hz)); if (c == 1) sample = -sample;
                out.write(sample); out.write(sample >> 8);
            }
        }
        return f;
    }
    static double rms(File f) throws Exception {
        byte[] bytes = Files.readAllBytes(f.toPath()); double sum = 0; int n = 0;
        for (int i = 200; i < bytes.length - 200; i += 2) { int v = (short) ((bytes[i] & 255) | bytes[i+1] << 8); sum += (double) v * v; n++; }
        return Math.sqrt(sum / n);
    }
    static RecordingLibrary.Recording importRecording(String name, int frames) throws Exception {
        RecordingLibrary library = new RecordingLibrary(new File(root, name));
        try (InputStream in = new FileInputStream(wav(name, 16000, 1, frames, 1000))) { return library.importWav(in, "Bandomasis įrašas"); }
    }
    static final class MockForge implements ForgeUpload.Rpc {
        JSONObject identity; ByteArrayOutputStream audio = new ByteArrayOutputStream();
        byte[] text = "Bandomasis pokalbio tekstas lietuviškai.\n".getBytes(StandardCharsets.UTF_8);
        String phase = "uploading"; int chunks, commits, results, calls; boolean dropChunk, wrongAck, failResult, wrongModel, neverComplete;
        JSONObject status() throws Exception {
            JSONObject j = new JSONObject(identity.toString()).put("version", 1).put("receivedBytes", audio.size()).put("phase", phase);
            if (phase.equals("completed")) j.put("resultBytes", text.length).put("resultSha256", Checks.sha(text)).put("model", wrongModel ? "Other" : ForgeUpload.MODEL);
            return j;
        }
        public JSONObject call(String host, String operation, JSONObject body) throws Exception {
            calls++;
            switch (operation) {
                case "transcription.capabilities": return new JSONObject().put("version", 1).put("format", "pcm16le-mono-16000").put("chunkBytes", 65536).put("maxBytes", Wav.MAX_PCM).put("engines", new JSONArray().put("kmynas-v4")).put("retainedAudio", true).put("resumable", true);
                case "transcription.begin":
                    if (identity == null) identity = new JSONObject(body.toString());
                    check(body.getString("jobId").equals(identity.getString("jobId"))); return status();
                case "transcription.chunk":
                    chunks++; byte[] bytes = Checks.base64(body.getString("dataBase64"), ForgeUpload.CHUNK);
                    check(body.getInt("offset") == audio.size() && Checks.sha(bytes).equals(body.getString("sha256"))); audio.write(bytes);
                    if (dropChunk) { dropChunk = false; throw new IOException("Simulated lost ACK after durable write"); }
                    JSONObject ack = status(); if (wrongAck) ack.put("receivedBytes", audio.size() - 2); return ack;
                case "transcription.commit":
                    commits++; check(audio.size() == identity.getLong("expectedBytes") && Checks.sha(audio.toByteArray()).equals(body.getString("sha256")));
                    phase = neverComplete ? "processing" : "completed"; return status();
                case "transcription.status": return status();
                case "transcription.result":
                    results++; if (failResult) { failResult = false; throw new IOException("Simulated result disconnect"); }
                    int offset = body.getInt("offset"); return new JSONObject().put("jobId", identity.getString("jobId")).put("source", identity.getString("source"))
                        .put("offset", offset).put("totalBytes", text.length).put("sha256", Checks.sha(text)).put("dataBase64", MindyLinkCrypto.b64(Arrays.copyOfRange(text, offset, Math.min(text.length, offset + ForgeUpload.CHUNK))));
                default: throw new AssertionError(operation);
            }
        }
    }
    static ForgeUpload uploader(MockForge mock) { return new ForgeUpload(mock, (s,p) -> {}, () -> {}, 2); }
    static final String SCOPE = String.join("", Collections.nCopies(64, "a"));
    public static void main(String[] args) throws Exception {
        root = new File(args[0]); check(root.mkdirs());
        test("HTTPS origins reject paths, credentials and cleartext", () -> {
            check(MindyLinkCrypto.server("https://EXAMPLE.com:443/").equals("https://example.com"));
            for (String value : Arrays.asList("http://localhost", "https://x/y", "https://u:p@x", "https://x/?k=v", "https://x/#secret")) rejects(() -> MindyLinkCrypto.server(value));
        });
        test("AES-GCM authenticates recipient, nonce, ciphertext and tag", () -> {
            byte[] key = new byte[32], nonce = new byte[12], plain = "tekstinė žinutė".getBytes(StandardCharsets.UTF_8), aad = MindyLinkCrypto.aad("id", "from", "to", 123);
            byte[] encrypted = MindyLinkCrypto.crypt(true, key, nonce, aad, plain);
            check(Arrays.equals(plain, MindyLinkCrypto.crypt(false, key, nonce, aad, encrypted)));
            rejects(() -> MindyLinkCrypto.crypt(false, key, nonce, MindyLinkCrypto.aad("id", "from", "other", 123), encrypted));
            encrypted[0] ^= 1; rejects(() -> MindyLinkCrypto.crypt(false, key, nonce, aad, encrypted));
        });
        test("Canonical Base64 and strict UTF8", () -> { rejects(() -> Checks.base64("YQ", 1)); rejects(() -> Checks.base64("YQ==", 0)); rejects(() -> Checks.utf8(new byte[]{(byte) 0xc0, (byte) 0xaf})); });
        test("16kHz mono normalization preserves PCM byte for byte", () -> {
            File source = wav("mono", 16000, 1, 1600, 700), target = new File(root, "mono.pcm"); Wav.normalize(source, target);
            check(Arrays.equals(Arrays.copyOfRange(Files.readAllBytes(source.toPath()), 44, 3244), Files.readAllBytes(target.toPath())));
        });
        test("Stereo opposing channels cancel without clipping", () -> { File source = wav("stereo", 16000, 2, 1600, 700), target = new File(root, "stereo.pcm"); Wav.normalize(source, target); check(rms(target) == 0); });
        test("48kHz resampling rejects out-of-band aliasing", () -> {
            File low = new File(root, "low.pcm"), high = new File(root, "high.pcm");
            Wav.normalize(wav("low", 48000, 1, 48000, 1000), low); Wav.normalize(wav("high", 48000, 1, 48000, 12000), high);
            check(low.length() == 32000 && high.length() == 32000 && rms(low) > 8000 && rms(high) < rms(low) / 500);
        });
        test("WAV rejects truncation, false lengths and float encoding", () -> {
            File file = wav("bad", 16000, 1, 100, 200); byte[] data = Files.readAllBytes(file.toPath());
            Files.write(file.toPath(), Arrays.copyOf(data, data.length - 1)); rejects(() -> Wav.inspect(file));
            data[20] = 3; Files.write(file.toPath(), data); rejects(() -> Wav.inspect(file));
        });
        test("Deleting selected IDs preserves unrelated recordings and exports",()->{
            RecordingLibrary.Recording r=importRecording("remove-one",1000);
            RecordingLibrary l=new RecordingLibrary(r.folder.getParentFile());
            File source=wav("unrelated-export",16000,1,800,400);
            RecordingLibrary.Recording keep;
            try(InputStream in=new FileInputStream(source)){keep=l.importWav(in,"Same title");}
            File jobs=new File(r.folder,"jobs");check(jobs.mkdir());check(new File(jobs,"test.txt").createNewFile());
            check(RecordingRemoval.remove(l,null,Collections.singletonList(r)).size()==1);
            check(!r.folder.exists()&&source.isFile()&&l.list().size()==1);keep.verify();
            rejects(()->RecordingRemoval.remove(l,null,Arrays.asList(keep,r)));keep.verify();
        });
        test("Delete all uses confirmation snapshot and excludes new arrivals",()->{
            RecordingLibrary.Recording first=importRecording("remove-all",1200);
            RecordingLibrary l=new RecordingLibrary(first.folder.getParentFile());
            try(InputStream in=new FileInputStream(first.original)){l.importWav(in,"Two");}
            List<RecordingLibrary.Recording> confirmed=l.list();
            RecordingLibrary.Recording later;
            try(InputStream in=new FileInputStream(first.original)){later=l.importWav(in,"Later");}
            check(RecordingRemoval.remove(l,null,confirmed).size()==2&&l.list().size()==1);later.verify();
            check(RecordingRemoval.remove(l,null,l.list()).size()==1&&l.list().isEmpty());
        });
        test("Imported originals remain unchanged and library commits only complete files", () -> {
            RecordingLibrary.Recording r = importRecording("library", 1000); r.verify(); check(r.origin.equals("imported-wav"));
            RecordingLibrary l = new RecordingLibrary(r.folder.getParentFile()); check(l.list().size() == 1);
            File partial = new File(l.root, UUID.randomUUID().toString()); check(partial.mkdir()); check(l.list().size() == 1);
            try (FileOutputStream out = new FileOutputStream(r.pcm, true)) { out.write(1); } rejects(r::verify);
        });
        test("Upload resumes same job after server write but lost ACK", () -> {
            RecordingLibrary.Recording r = importRecording("resume", 80000); MockForge mock = new MockForge(); mock.dropChunk = true;
            rejects(() -> uploader(mock).send(r, SCOPE, "forge", "call")); check(mock.audio.size() == ForgeUpload.CHUNK);
            ForgeUpload.Result result = uploader(mock).send(r, SCOPE, "forge", "call"); check(result.phase.equals("completed") && mock.audio.size() == r.pcmBytes && mock.commits == 1);
            int calls = mock.calls; uploader(mock).send(r, SCOPE, "forge", "call"); check(mock.calls == calls);
        });
        test("Wrong ACK cannot commit or mark upload completed", () -> {
            RecordingLibrary.Recording r = importRecording("bad-ack", 40000); MockForge mock = new MockForge(); mock.wrongAck = true;
            rejects(() -> uploader(mock).send(r, SCOPE, "forge", "call")); check(mock.commits == 0);
        });
        test("Transcript disconnect retries result without repeating audio", () -> {
            RecordingLibrary.Recording r = importRecording("result-retry", 1000); MockForge mock = new MockForge(); mock.failResult = true;
            rejects(() -> uploader(mock).send(r, SCOPE, "forge", "call")); int chunks = mock.chunks;
            ForgeUpload.Result result = uploader(mock).send(r, SCOPE, "forge", "call"); check(result.transcript.isFile() && mock.chunks == chunks && mock.commits == 1);
        });
        test("Processing remains processing after bounded polling", () -> {
            RecordingLibrary.Recording r = importRecording("processing", 1000); MockForge mock = new MockForge(); mock.neverComplete = true;
            ForgeUpload.Result result = uploader(mock).send(r, SCOPE, "forge", "call"); check(result.phase.equals("processing") && result.transcript == null && mock.results == 0);
        });
        test("Other speech model never becomes a verified transcript", () -> {
            RecordingLibrary.Recording r = importRecording("model", 1000); MockForge mock = new MockForge(); mock.wrongModel = true;
            rejects(() -> uploader(mock).send(r, SCOPE, "forge", "call")); check(mock.results == 0);
        });
        test("Cancellation before work sends no network request", () -> {
            RecordingLibrary.Recording r = importRecording("cancel", 1000); MockForge mock = new MockForge();
            Thread.currentThread().interrupt(); try { rejects(() -> uploader(mock).send(r, SCOPE, "forge", "call")); } finally { Thread.interrupted(); } check(mock.calls == 0);
        });
        test("SMEP read command matches known frame CRC", () -> {
            byte[] command = BudsWire.readStates(); check(command.length == 10 && command[0] == (byte) 0xfc && command[9] == (byte) 0xcc && command[3] == 1 && command[4] == 0x44);
            check(BudsWire.crc("123456789".getBytes(StandardCharsets.US_ASCII), 0, 9) == 0x31c3);
        });
        test("SMEP parser validates previously captured real D003 response", () -> {
            File captured = new File("../research/dashboard-probe/after-case-cycle-smep.json.rx.bin");
            if (!captured.isFile()) captured = new File("../research/dashboard-probe/after-case-cycle-smep.rx.bin");
            try (InputStream in = new FileInputStream(captured)) { BudsWire.Status s = BudsWire.read(in); check(s.hasDataProbe() && !s.hasInstructionProbe() && s.left == 100 && s.right == 93 && s.coupled); }
        });
        test("I004 instruction tag is distinct from the earlier data marker", () -> {
            Map<Integer,byte[]> properties = new LinkedHashMap<>(); properties.put(550,"Synthetic test name".getBytes(StandardCharsets.UTF_8)); properties.put(0x7f23,"Galaxy Buds4 Pro".getBytes(StandardCharsets.UTF_8));
            BudsWire.Status s = new BudsWire.Status(properties); check(s.hasInstructionProbe() && !s.hasDataProbe());
            properties.put(547,"Galaxy Buds4 Pro".getBytes(StandardCharsets.UTF_8)); check(!new BudsWire.Status(properties).hasInstructionProbe());
        });
        test("Real R005 reply preserves raw frame and decodes SCO state", () -> {
            byte[] wire=Files.readAllBytes(new File("../research/audio-state-probe/after-R005-smep.json.rx.bin").toPath());
            BudsWire.Status s=BudsWire.read(new ByteArrayInputStream(wire));
            check(s.hasScoStateProbe()&&!s.hasLeStateProbe()&&s.coupled);
            check(Boolean.FALSE.equals(s.audioState().get("ready"))&&Long.valueOf(0).equals(s.audioState().get("sample_rate_hz")));
            check(s.rawFrame.length>16&&s.rawFrame[0]==(byte)0xfc);
            check(Arrays.equals(BudsWire.read(new ByteArrayInputStream(s.rawFrame)).rawFrame,s.rawFrame));
            byte[] bad=s.rawFrame.clone();bad[bad.length-4]^=1;rejects(()->BudsWire.read(new ByteArrayInputStream(bad)));
        });
        test("R005 rejects ambiguous identity, invalid length and readiness", () -> {
            Map<Integer,byte[]> p=new LinkedHashMap<>();p.put(550,"Synthetic Buds".getBytes(StandardCharsets.UTF_8));p.put(0x7f24,new byte[16]);
            p.put(547,"Galaxy Buds4 Pro".getBytes(StandardCharsets.UTF_8));rejects(()->new BudsWire.Status(p));p.remove(547);
            p.put(0x7f24,new byte[15]);rejects(()->new BudsWire.Status(p));p.put(0x7f24,new byte[16]);
            p.get(0x7f24)[4]=2;rejects(()->new BudsWire.Status(p));p.get(0x7f24)[4]=1;
            p.get(0x7f24)[8]=(byte)0x80;p.get(0x7f24)[9]=(byte)0x3e;
            BudsWire.Status s=new BudsWire.Status(p);check(Boolean.TRUE.equals(s.audioState().get("ready"))&&Long.valueOf(16000).equals(s.audioState().get("sample_rate_hz")));
        });
        test("R006 fixed fields decode without treating stale config as active", () -> {
            Map<Integer,byte[]> p=new LinkedHashMap<>();p.put(550,"Synthetic Buds".getBytes(StandardCharsets.UTF_8));
            p.put(0x7f25,new byte[]{0x00,0x7d,0,0,0,0,0});p.put(0x7f26,new byte[]{3,32,0,0,0,0,0,0,0});
            p.put(0x7f27,new byte[]{0,0,0,0,1,2,3,0x10,0,0x40,1,0x20,0,(byte)0xf,0,0});
            BudsWire.Status s=new BudsWire.Status(p);Map<String,Object> a=s.audioState();
            check(s.hasLeStateProbe()&&!s.hasScoStateProbe()&&Long.valueOf(32000).equals(a.get("sample_rate_hz")));
            check(Integer.valueOf(3).equals(a.get("channels"))&&Integer.valueOf(32).equals(a.get("bits")));
            check("0x20014000".equals(a.get("dma_buffer_pointer"))&&Long.valueOf(3840).equals(a.get("dma_buffer_bytes")));
            check(Boolean.FALSE.equals(a.get("active_stream_confirmed"))&&Boolean.FALSE.equals(a.get("diagnostic_pcm_export")));
            p.put(0x7f24,new byte[16]);rejects(()->new BudsWire.Status(p));p.remove(0x7f24);
            p.remove(0x7f26);rejects(()->new BudsWire.Status(p));
        });
        RelayTests.run();
        test("R007 descriptor words stay distinct from audio samples", () -> {
            Map<Integer,byte[]> p=new LinkedHashMap<>();p.put(550,"Synthetic Buds".getBytes(StandardCharsets.UTF_8));
            p.put(0x7f28,new byte[]{0,0x20,8,0x20,0,0,0});p.put(0x7f29,new byte[]{(byte)0xe0,1,0,0,0,0x20,0x0a,0x20,0});
            p.put(0x7f2a,new byte[]{0,0x40,8,0x20,2,0,0,0,0,0,0,0,(byte)0x80,7,0,0});
            BudsWire.Status s=new BudsWire.Status(p);Map<String,Object> a=s.audioState();
            check(s.hasScoBufferProbe()&&"0x20082000".equals(a.get("processed_tx_buffer_pointer")));
            check("0x200a2000".equals(a.get("mic_capture_dma_pointer"))&&Long.valueOf(480).equals(a.get("btpcm_playback_dma_bytes")));
            check("0x20084000".equals(a.get("speaker_playback_dma_pointer"))&&Long.valueOf(1920).equals(a.get("speaker_playback_dma_bytes")));
            check(Boolean.FALSE.equals(a.get("diagnostic_pcm_export"))&&Boolean.FALSE.equals(a.get("active_stream_confirmed")));
            p.put(0x7f24,new byte[16]);rejects(()->new BudsWire.Status(p));p.remove(0x7f24);
            p.put(0x7f28,new byte[6]);rejects(()->new BudsWire.Status(p));
        });
        CallAudioTests.run();
        BudsCallCaptureTests.run();
        test("Android language defaults to English and supports a persistent Lithuanian choice",()->{
            try{
                for(String code:new String[]{null,"","en","unsupported","lt","en","lt"}){
                    AppText.androidLanguage(code);
                    check(AppText.t("Settings","Nustatymai").equals("lt".equals(code)?"Nustatymai":"Settings"));
                }
            }finally{AppText.androidLanguage("lt");}
        });
        UpdateTests.run();
        CompactCaptureTests.run();
        System.out.println("TOTAL " + passed + " tests passed");
    }
}
