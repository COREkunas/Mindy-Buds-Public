package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Resumable selected-file upload compatible with Forge's PendantTranscriptionJobs. */
public final class ForgeUpload {
    public interface Rpc { JSONObject call(String host, String operation, JSONObject body) throws Exception; }
    public interface Progress { void update(String message, int percent); }
    public interface Pause { void once() throws Exception; }
    public static final int CHUNK = 65536, MAX_RESULT = 8 * 1024 * 1024;
    public static final String MODEL = "Kmynas v4 · original";
    public static final class Result {
        public final String phase, job; public final File transcript;
        Result(String phase, String job, File transcript) { this.phase = phase; this.job = job; this.transcript = transcript; }
    }
    private final Rpc rpc; private final Progress progress; private final Pause pause; private final int polls;
    public ForgeUpload(Rpc rpc, Progress progress) { this(rpc, progress, () -> Thread.sleep(1000), 15); }
    ForgeUpload(Rpc rpc, Progress progress, Pause pause, int polls) { this.rpc = rpc; this.progress = progress; this.pause = pause; this.polls = polls; }
    private JSONObject call(String host, String name, JSONObject body) throws Exception {
        Checks.cancelled(); JSONObject response = rpc.call(host, "transcription." + name, body); Checks.cancelled(); return response;
    }
    private static void local(JSONObject state, RecordingLibrary.Recording r, String scope, String host, String kind) throws Exception {
        Checks.require(state.getInt("version") == 1 && state.getString("recording").equals(r.id) && state.getString("source").equals(r.sourceHash)
            && state.getString("pcmSha256").equals(r.pcmHash) && state.getLong("expectedBytes") == r.pcmBytes && state.getString("scope").equals(scope)
            && state.getString("host").equals(host) && state.getString("kind").equals(kind), AppText.t("Saved transfer belongs to another recording or account.","Išsaugotas siuntimas priklauso kitam įrašui arba paskyrai."));
        Checks.id(state.getString("jobId"));
    }
    private static String remote(JSONObject reply, JSONObject state) throws Exception {
        long bytes = state.getLong("expectedBytes"), received = reply.getLong("receivedBytes"); String phase = reply.getString("phase");
        Checks.require(reply.getInt("version") == 1 && reply.getString("jobId").equals(state.getString("jobId")) && reply.getString("source").equals(state.getString("source"))
            && reply.getLong("expectedBytes") == bytes && reply.getString("language").equals("lt") && reply.getString("engine").equals("kmynas-v4")
            && reply.getBoolean("retainAudio") && reply.getString("kind").equals(state.getString("kind")) && received >= 0 && received <= bytes && received % 2 == 0,
            AppText.t("Forge returned a different recording, model or audio size.","Forge atsakymo įrašas, modelis arba garso dydis nesutampa."));
        Checks.require(Arrays.asList("uploading", "processing", "completed", "failed", "interrupted", "cancelled").contains(phase), AppText.t("Unknown Forge status.","Neatpažinta Forge būsena."));
        Checks.require(!(phase.equals("processing") || phase.equals("completed")) || received == bytes, AppText.t("Forge hasn’t received the entire recording.","Forge neturi viso įrašo.")); return phase;
    }
    private static void save(File journal, JSONObject state, String phase, long received) throws Exception {
        state.put("phase", phase).put("receivedBytes", received).put("updatedAt", System.currentTimeMillis()); Checks.atomicJson(journal, state);
    }
    public Result send(RecordingLibrary.Recording recording, String scope, String host, String kind) throws Exception {
        Checks.hash(scope); Checks.require(host != null && !host.isEmpty() && host.length() <= 200 && (kind.equals("call") || kind.equals("meeting")), AppText.t("Invalid Forge destination or recording type.","Netinkamas Forge gavėjas arba įrašo tipas."));
        progress.update(AppText.t("Checking selected recording…","Tikrinamas pasirinktas įrašas…"), 0); recording.verify();
        File jobs = new File(recording.folder, "jobs"); Checks.require(jobs.isDirectory() || jobs.mkdir(), AppText.t("Couldn’t save transfer progress.","Nepavyko išsaugoti siuntimo būsenos."));
        // Kind is part of identity: a call and a meeting are distinct explicit jobs.
        String stem = Checks.sha((scope + "\0" + kind).getBytes(StandardCharsets.UTF_8));
        File journal = new File(jobs, stem + ".json"), transcript = new File(jobs, stem + ".txt"); JSONObject state;
        if (journal.exists()) { state = Checks.json(journal, 16384); local(state, recording, scope, host, kind); }
        else {
            state = new JSONObject().put("version", 1).put("recording", recording.id).put("scope", scope).put("host", host).put("kind", kind)
                .put("jobId", UUID.randomUUID().toString()).put("source", recording.sourceHash).put("pcmSha256", recording.pcmHash).put("expectedBytes", recording.pcmBytes);
            save(journal, state, "prepared", 0);
        }
        String job = state.getString("jobId");
        if (state.optString("phase").equals("completed")) {
            verifiedText(transcript, state.getInt("resultBytes"), state.getString("resultSha256"));
            return new Result("completed", job, transcript);
        }
        JSONObject caps = call(host, "capabilities", new JSONObject()); boolean kmynas = false; JSONArray engines = caps.optJSONArray("engines");
        if (engines != null) for (int i = 0; i < engines.length(); i++) if (engines.getString(i).equals("kmynas-v4")) kmynas = true;
        Checks.require(caps.getInt("version") == 1 && caps.getString("format").equals("pcm16le-mono-16000") && caps.getInt("chunkBytes") == CHUNK
            && caps.getLong("maxBytes") >= recording.pcmBytes && kmynas && caps.getBoolean("retainedAudio") && caps.getBoolean("resumable"),
            AppText.t("This Forge version needs Kmynas v4 recording support. Audio hasn’t been sent.","Šiai Forge versijai reikia Kmynas v4 įrašų palaikymo. Garsas dar nesiųstas."));
        JSONObject reply = call(host, "begin", new JSONObject().put("jobId", job).put("source", recording.sourceHash).put("expectedBytes", recording.pcmBytes)
            .put("language", "lt").put("engine", "kmynas-v4").put("retainAudio", true).put("kind", kind).put("label", recording.label));
        String phase = remote(reply, state); long offset = reply.getLong("receivedBytes");
        save(journal, state, phase.equals("completed") ? "receiving" : phase, offset);
        if (!phase.equals("processing") && !phase.equals("completed")) {
            Checks.require(phase.equals("uploading") || (phase.equals("failed") || phase.equals("interrupted")) && offset == recording.pcmBytes,
                AppText.t("Can’t resume this Forge job right now. The local recording is saved.","Šio Forge darbo dabar tęsti negalima. Vietinis įrašas išsaugotas."));
            byte[] buffer = new byte[CHUNK];
            try (RandomAccessFile in = new RandomAccessFile(recording.pcm, "r")) {
                in.seek(offset);
                while (offset < recording.pcmBytes) {
                    Checks.cancelled(); int n = (int) Math.min(buffer.length, recording.pcmBytes - offset); in.readFully(buffer, 0, n); byte[] chunk = Arrays.copyOf(buffer, n);
                    try { reply = call(host, "chunk", new JSONObject().put("jobId", job).put("offset", offset).put("dataBase64", MindyLinkCrypto.b64(chunk)).put("sha256", Checks.sha(chunk))); }
                    finally { Arrays.fill(chunk, (byte) 0); }
                    Checks.require(remote(reply, state).equals("uploading") && reply.getLong("receivedBytes") == offset + n, AppText.t("Forge acknowledged an unexpected recording position.","Forge patvirtino netikėtą įrašo poziciją."));
                    offset += n; save(journal, state, "uploading", offset); progress.update(AppText.t("Sending to Forge…","Siunčiama į Forge…"), (int) (offset * 100 / recording.pcmBytes));
                }
            } finally { Arrays.fill(buffer, (byte) 0); }
            Checks.require(recording.pcm.length() == recording.pcmBytes && Checks.sha(recording.pcm).equals(recording.pcmHash), AppText.t("The audio file changed during transfer.","Siunčiant pasikeitė garso failas."));
            reply = call(host, "commit", new JSONObject().put("jobId", job).put("sha256", recording.pcmHash)); phase = remote(reply, state);
            Checks.require(phase.equals("processing") || phase.equals("completed"), AppText.t("Forge didn’t accept the completed recording.","Forge nepriėmė užbaigto įrašo."));
        }
        save(journal, state, phase.equals("completed") ? "receiving" : phase, recording.pcmBytes); progress.update(AppText.t("Forge received the audio. Preparing transcript…","Garsas gautas Forge. Ruošiamas tekstas…"), 100);
        for (int i = 0; phase.equals("processing") && i < polls; i++) {
            Checks.cancelled(); pause.once(); reply = call(host, "status", new JSONObject().put("jobId", job)); phase = remote(reply, state); save(journal, state, phase.equals("completed") ? "receiving" : phase, recording.pcmBytes);
        }
        if (!phase.equals("completed")) return new Result(phase, job, null);
        int size = reply.getInt("resultBytes"); String hash = Checks.hash(reply.getString("resultSha256"));
        Checks.require(size > 0 && size <= MAX_RESULT && reply.getString("model").equals(MODEL), AppText.t("Invalid transcript size or model.","Netinkamas transkripto dydis arba modelis."));
        File incoming = new File(jobs, stem + ".part");
        try (FileOutputStream out = new FileOutputStream(incoming)) {
            int at = 0;
            while (at < size) {
                JSONObject part = call(host, "result", new JSONObject().put("jobId", job).put("offset", at)); int expected = Math.min(CHUNK, size - at);
                Checks.require(part.getString("jobId").equals(job) && part.getString("source").equals(recording.sourceHash) && part.getInt("offset") == at
                    && part.getInt("totalBytes") == size && part.getString("sha256").equals(hash), AppText.t("Transcript segment belongs to a different recording.","Transkripto dalis priklauso kitam įrašui."));
                byte[] bytes = Checks.base64(part.getString("dataBase64"), expected);
                try { Checks.require(bytes.length == expected, AppText.t("Incomplete transcript.","Nukirstas transkriptas.")); out.write(bytes); at += bytes.length; }
                finally { Arrays.fill(bytes, (byte) 0); }
            }
            out.getFD().sync();
        }
        String text = verifiedText(incoming, size, hash); Checks.atomicBytes(transcript, text.getBytes(StandardCharsets.UTF_8));
        state.put("resultBytes", size).put("resultSha256", hash).put("model", MODEL); save(journal, state, "completed", recording.pcmBytes);
        java.nio.file.Files.deleteIfExists(incoming.toPath()); progress.update(AppText.t("Verified transcript saved.","Patikrintas transkriptas išsaugotas."), 100);
        return new Result("completed", job, transcript);
    }
    static String verifiedText(File file, int bytes, String hash) throws Exception {
        Checks.require(bytes > 0 && bytes <= MAX_RESULT && file.isFile() && file.length() == bytes, AppText.t("Completed transcript missing.","Trūksta užbaigto transkripto."));
        byte[] data; try (InputStream in = new FileInputStream(file)) { data = Checks.readBounded(in, MAX_RESULT); }
        try { Checks.require(Checks.sha(data).equals(Checks.hash(hash)), AppText.t("Transcript checksum mismatch.","Nesutampa transkripto kontrolinė suma.")); String text = Checks.utf8(data); Checks.require(!text.trim().isEmpty() && text.indexOf('\0') < 0, AppText.t("Invalid transcript text.","Netinkamas transkripto tekstas.")); return text; }
        finally { Arrays.fill(data, (byte) 0); }
    }
}
