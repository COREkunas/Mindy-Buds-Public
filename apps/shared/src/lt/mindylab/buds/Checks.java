package lt.mindylab.buds;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

public final class Checks {
    private Checks() {}
    public static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
    public static void cancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(AppText.t("Action canceled.","Veiksmas sustabdytas."));
    }
    public static byte[] readBounded(InputStream in, int maximum) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192]; int n;
        while ((n = in.read(buffer)) != -1) {
            cancelled(); require(out.size() <= maximum - n, AppText.t("File or response too large.","Failas arba atsakymas per didelis."));
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
    public static String utf8(byte[] data) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
    }
    public static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length * 2);
        for (byte v : bytes) b.append(String.format(Locale.ROOT, "%02x", v & 255));
        return b.toString();
    }
    public static String sha(byte[] data) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    public static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[65536]; int n;
            while ((n = in.read(buffer)) != -1) { cancelled(); digest.update(buffer, 0, n); }
        }
        return hex(digest.digest());
    }
    public static void atomicBytes(File target, byte[] bytes) throws IOException {
        File parent = target.getAbsoluteFile().getParentFile();
        require(parent.isDirectory() || parent.mkdirs(), AppText.t("Couldn’t create data folder.","Nepavyko sukurti duomenų aplanko."));
        File temporary = new File(parent, target.getName() + ".tmp-" + UUID.randomUUID());
        try {
            try (FileOutputStream out = new FileOutputStream(temporary)) { out.write(bytes); out.getFD().sync(); }
            try { Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary.toPath()); }
    }
    public static void atomicJson(File target, JSONObject object) throws Exception {
        atomicBytes(target, object.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    public static JSONObject json(File file, int max) throws Exception {
        try (InputStream in = new FileInputStream(file)) { return new JSONObject(utf8(readBounded(in, max))); }
    }
    public static String id(String value) throws IOException {
        require(value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), AppText.t("Invalid recording ID.","Netinkamas įrašo identifikatorius."));
        return value;
    }
    public static String hash(String value) throws IOException {
        require(value != null && value.matches("[0-9a-f]{64}"), AppText.t("Invalid file checksum.","Netinkama failo kontrolinė suma.")); return value;
    }
    public static byte[] base64(String value, int max) throws IOException {
        require(value.length() <= ((long) max + 2) / 3 * 4, AppText.t("Response too large.","Atsakymas per didelis."));
        try {
            byte[] result = Base64.getDecoder().decode(value);
            require(result.length <= max && Base64.getEncoder().encodeToString(result).equals(value), AppText.t("Invalid Base64 encoding.","Netinkamas Base64 kodavimas."));
            return result;
        } catch (IllegalArgumentException e) { throw new IOException(AppText.t("Invalid Base64 encoding.","Netinkamas Base64 kodavimas."), e); }
    }
}
