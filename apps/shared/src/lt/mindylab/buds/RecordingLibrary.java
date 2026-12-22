package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;

/** A committed manifest is the only way a recording becomes visible. */
public final class RecordingLibrary {
    public final File root;
    public RecordingLibrary(File root) throws IOException {
        this.root = root.getCanonicalFile();
        Checks.require(this.root.isDirectory() || this.root.mkdirs(), AppText.t("Couldn’t open the recording library.","Nepavyko atverti įrašų bibliotekos."));
    }
    public static final class Recording {
        public final String id, label, sourceHash, pcmHash, origin;
        public final long createdAt, pcmBytes;
        public final File folder, original, pcm, playback;
        public final int sourceRate, sourceChannels;
        public final boolean partial;
        Recording(File folder, JSONObject j) throws Exception {
            this.folder = folder; id = Checks.id(j.getString("id"));
            Checks.require(folder.getName().equals(id) && j.getInt("version") == 1, AppText.t("Invalid recording metadata.","Netinkamas įrašo aprašas."));
            label = title(j.getString("label")); sourceHash = Checks.hash(j.getString("sourceSha256")); pcmHash = Checks.hash(j.getString("pcmSha256"));
            createdAt = j.getLong("createdAt"); pcmBytes = j.getLong("pcmBytes"); origin = j.getString("origin");
            sourceRate = j.getInt("sourceRate"); sourceChannels = j.getInt("sourceChannels");
            partial = j.optBoolean("partial", false);
            Checks.require(pcmBytes > 0 && pcmBytes <= Wav.MAX_PCM && pcmBytes % 2 == 0 && createdAt > 0, AppText.t("Invalid recording size.","Netinkamas įrašo dydis."));
            Checks.require(origin.equals("imported-wav") || origin.equals("buds-export") || origin.equals("imported-bca"), AppText.t("Unknown recording source.","Nežinoma įrašo kilmė."));
            original = new File(folder, "original.wav"); pcm = new File(folder, "forge.pcm"); playback = new File(folder, "playback.wav");
            Checks.require(original.isFile() && pcm.isFile() && pcm.length() == pcmBytes && playback.isFile(), AppText.t("Recording files missing. The original won’t be changed.","Įrašo failų trūksta. Originalas nebus keičiamas."));
        }
        public double seconds() { return pcmBytes / 32000.0; }
        public String originDescription() { return (origin.equals("imported-bca") ? AppText.t("BCA audio with unverified device origin","BCA garso duomenys; įrenginio kilmė nepatvirtinta") : origin.equals("buds-export") ? AppText.t("Earbud export","Ausinių eksportas") : AppText.t("Imported WAV","Importuotas WAV")) + (partial ? AppText.t(" · AUDIO GAPS"," · SU GARSO TARPAIS") : ""); }
        public void verify() throws Exception {
            Checks.require(Checks.sha(original).equals(sourceHash) && pcm.length() == pcmBytes && Checks.sha(pcm).equals(pcmHash), AppText.t("Recording file changed. Transfer stopped.","Pasikeitė įrašo failas. Siuntimas sustabdytas."));
        }
        @Override public String toString() { return label; }
    }
    public static String title(String input) throws IOException {
        String result = input == null ? "" : input.trim();
        Checks.require(!result.isEmpty() && result.length() <= 120 && !result.matches("(?s).*[\\x00-\\x1f\\x7f].*"), AppText.t("Name must contain 1 to 120 characters.","Pavadinimas turi būti 1–120 ženklų.")); return result;
    }
    public synchronized Recording importWav(InputStream source, String label) throws Exception {
        return storeWav(source,label,null);
    }
    /** File/stream ingestion only. The live adapter must separately verify device capability.
     * A broken BCA stream never commits a library entry or starts a Forge upload. */
    public synchronized Recording importBca(InputStream source,String label) throws Exception {
        title(label);File temporary=new File(root,".bca-"+UUID.randomUUID());
        try {
            CallAudio.Result decoded=CallAudio.convert(source,temporary);
            try(InputStream wav=new FileInputStream(decoded.wav)){return storeWav(wav,label,decoded);}
        } finally {
            File[] files=temporary.listFiles();if(files!=null)for(File f:files)if(f.isFile())Files.deleteIfExists(f.toPath());
            Files.deleteIfExists(temporary.toPath());
        }
    }
    public synchronized Recording importDecoded(CallAudio.Result capture,String label) throws Exception {
        try(InputStream wav=new FileInputStream(capture.wav)){return storeWav(wav,label,capture);}
    }
    private Recording storeWav(InputStream source,String label,CallAudio.Result capture) throws Exception {
        title(label); String id = UUID.randomUUID().toString(); File folder = new File(root, id);
        Checks.require(folder.mkdir(), AppText.t("Couldn’t create recording.","Nepavyko sukurti įrašo."));
        File original = new File(folder, "original.wav"), pcm = new File(folder, "forge.pcm");
        // Incomplete folders deliberately remain recoverable but are never listed.
        try (FileOutputStream out = new FileOutputStream(original)) {
            byte[] buffer = new byte[65536]; long count = 0; int n;
            while ((n = source.read(buffer)) != -1) {
                Checks.cancelled(); count += n; Checks.require(count <= Wav.MAX_FILE, AppText.t("WAV exceeds the 1 GiB limit.","WAV failas per didelis (iki 1 GiB).")); out.write(buffer, 0, n);
            }
            out.getFD().sync();
        }
        Wav.Info format = Wav.inspect(original); long bytes = Wav.normalize(original, pcm);
        if(capture==null)Wav.wrap(pcm, new File(folder, "playback.wav"));
        else {
            // Only playback is balanced. Export still uses original.wav.
            CallPlayback.render(original,new File(folder,"playback.wav"),true);
            Files.copy(capture.report.toPath(),new File(folder,"capture.json").toPath());
            Files.copy(capture.local.toPath(),new File(folder,"local-native.wav").toPath());
            Files.copy(capture.remote.toPath(),new File(folder,"remote-native.wav").toPath());
        }
        JSONObject manifest = new JSONObject().put("version", 1).put("id", id).put("label", label.trim())
            .put("createdAt", System.currentTimeMillis()).put("origin", capture==null?"imported-wav":"imported-bca")
            .put("partial",capture!=null&&capture.partial)
            .put("sourceRate", format.rate).put("sourceChannels", format.channels)
            .put("sourceSha256", Checks.sha(original)).put("pcmSha256", Checks.sha(pcm)).put("pcmBytes", bytes)
            .put("forgeFormat", "pcm16le-mono-16000").put("mix", format.channels == 2 ? "average-left-right" : "mono")
            .put("resampler", "windowed-sinc65-downsample-linear8k-upsample-v1");
        Checks.atomicJson(new File(folder, "recording.json"), manifest);
        return new Recording(folder, manifest);
    }
    public List<Recording> list() throws Exception {
        File[] directories = root.listFiles(); Checks.require(directories != null, AppText.t("Couldn’t read the library.","Nepavyko perskaityti bibliotekos."));
        ArrayList<Recording> result = new ArrayList<>();
        for (File folder : directories) {
            if (!folder.getName().matches("[0-9a-f-]{36}") || !folder.isDirectory() || Files.isSymbolicLink(folder.toPath())) continue;
            File manifest = new File(folder, "recording.json"); if (!manifest.isFile()) continue;
            try { result.add(new Recording(folder, Checks.json(manifest, 16384))); }
            catch (Exception invalid) { /* A corrupt/incomplete entry must not masquerade as a finished recording. */ }
        }
        result.sort((a,b) -> Long.compare(b.createdAt, a.createdAt)); return result;
    }
    public File transcript(Recording recording, String scope) throws Exception {
        File jobs = new File(recording.folder, "jobs"); return new File(jobs, Checks.hash(scope) + ".txt");
    }
}
