package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Current-user Windows DPAPI. Secrets pass over stdin, never command arguments. */
final class DesktopVault {
    private final File file, helper;
    DesktopVault(File data, File helper) { file = new File(data, "account.dpapi"); this.helper = helper; }
    private byte[] transform(byte[] input, String operation) throws Exception {
        Checks.require(helper.isFile(), "Nerastas Windows paskyros saugojimo modulis.");
        File shell = new File(System.getenv("SystemRoot"), "System32/WindowsPowerShell/v1.0/powershell.exe");
        Process process = new ProcessBuilder(shell.getPath(), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", helper.getAbsolutePath(), "-Operation", operation).redirectErrorStream(true).start();
        Timer deadline = new Timer("Buds-DPAPI-timeout", true);
        deadline.schedule(new TimerTask() { @Override public void run() { process.destroyForcibly(); } }, 15000);
        byte[] encoded = Base64.getEncoder().encode(input), output = null;
        try {
            try (OutputStream out = process.getOutputStream()) { out.write(encoded); out.write('\n'); }
            try (InputStream in = process.getInputStream()) { output = Checks.readBounded(in, 1024 * 1024); }
            Checks.require(process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0, "Windows negalėjo apsaugoti arba atverti paskyros. Prisijunkite iš naujo.");
            return Checks.base64(new String(output, StandardCharsets.US_ASCII).trim(), 65536);
        } finally { deadline.cancel(); process.destroyForcibly(); Arrays.fill(encoded, (byte) 0); if (output != null) Arrays.fill(output, (byte) 0); }
    }
    void save(MindyLinkClient.Account account) throws Exception {
        byte[] plain = account.json().toString().getBytes(StandardCharsets.UTF_8);
        try { Checks.atomicBytes(file, transform(plain, "Protect")); } finally { Arrays.fill(plain, (byte) 0); }
    }
    MindyLinkClient.Account load() throws Exception {
        if (!file.isFile()) return null; byte[] cipher, plain;
        try (InputStream in = new FileInputStream(file)) { cipher = Checks.readBounded(in, 65536); }
        plain = transform(cipher, "Unprotect");
        try { return new MindyLinkClient.Account(new JSONObject(Checks.utf8(plain))); } finally { Arrays.fill(plain, (byte) 0); }
    }
    void clear() throws Exception { java.nio.file.Files.deleteIfExists(file.toPath()); }
}
