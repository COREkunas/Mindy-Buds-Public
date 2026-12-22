package lt.mindylab.buds;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class AndroidVault {
    private static final String ALIAS = "MindyBuds.account.v1";
    private final File file;
    AndroidVault(Context context) { file = new File(context.getNoBackupFilesDir(), "account.sealed"); }
    private javax.crypto.SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (store.containsAlias(ALIAS)) return (javax.crypto.SecretKey) store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build()); return gen.generateKey();
    }
    void save(MindyLinkClient.Account account) throws Exception {
        byte[] plain = account.json().toString().getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key()); cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
            Checks.atomicJson(file, new JSONObject().put("version", 1).put("nonce", MindyLinkCrypto.b64(cipher.getIV())).put("ciphertext", MindyLinkCrypto.b64(cipher.doFinal(plain))));
        } finally { Arrays.fill(plain, (byte) 0); }
    }
    MindyLinkClient.Account load() throws Exception {
        if (!file.isFile()) return null; JSONObject stored = Checks.json(file, 65536); Checks.require(stored.getInt("version") == 1, AppText.t("Unknown account storage version.","Neatpažinta paskyros saugojimo versija."));
        byte[] nonce = Checks.base64(stored.getString("nonce"), 12); Checks.require(nonce.length == 12, AppText.t("Invalid account encryption.","Netinkamas paskyros šifravimas."));
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, nonce)); cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
        byte[] plain = cipher.doFinal(Checks.base64(stored.getString("ciphertext"), 32768));
        try { return new MindyLinkClient.Account(new JSONObject(Checks.utf8(plain))); } finally { Arrays.fill(plain, (byte) 0); }
    }
    void clear() throws Exception { java.nio.file.Files.deleteIfExists(file.toPath()); KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null); if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS); }
}
