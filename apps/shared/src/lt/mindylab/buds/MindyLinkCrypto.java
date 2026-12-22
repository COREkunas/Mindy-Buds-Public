package lt.mindylab.buds;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Wire-compatible with the owner's MindyLink v2 clients. Never persists passwords. */
public final class MindyLinkCrypto {
    private MindyLinkCrypto() {}
    public static String server(String value) throws Exception {
        URI u = new URI(value.trim());
        Checks.require("https".equals(u.getScheme()) && u.getHost() != null && u.getRawUserInfo() == null
            && u.getRawQuery() == null && u.getRawFragment() == null
            && (u.getPath().isEmpty() || u.getPath().equals("/"))
            && (u.getPort() == -1 || u.getPort() > 0 && u.getPort() <= 65535),
            AppText.t("Enter the HTTPS MindyLink server address without a path.","Įveskite HTTPS MindyLink serverio adresą be papildomo kelio."));
        String host = u.getHost().toLowerCase(Locale.ROOT);
        return "https://" + host + (u.getPort() == -1 || u.getPort() == 443 ? "" : ":" + u.getPort());
    }
    public static String email(String text) throws Exception {
        String result = text.trim().toLowerCase(Locale.ROOT);
        Checks.require(result.length() >= 3 && result.length() <= 254 && result.contains("@"), AppText.t("Enter your MindyLink email.","Įveskite MindyLink el. paštą."));
        return result;
    }
    public static byte[] derive(char[] password, String email, String purpose) throws Exception {
        Checks.require(purpose.equals("auth") || purpose.equals("e2e"), "Netinkama rakto paskirtis.");
        PBEKeySpec spec = new PBEKeySpec(password, ("mindylink-" + purpose + "-v1\0" + email(email))
            .getBytes(StandardCharsets.UTF_8), 310000, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }
    public static byte[] aad(String id, String from, String to, long at) {
        return ("mindylink-relay-v2\n" + id + "\n" + from + "\n" + to + "\nforge-control\n" + at).getBytes(StandardCharsets.UTF_8);
    }
    public static byte[] crypt(boolean encrypt, byte[] key, byte[] nonce, byte[] aad, byte[] data) throws Exception {
        Checks.require(key.length == 32 && nonce.length == 12, AppText.t("Invalid encryption key.","Netinkamas šifravimo raktas."));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad); return c.doFinal(data);
    }
    public static String b64(byte[] value) { return Base64.getEncoder().encodeToString(value); }
}
