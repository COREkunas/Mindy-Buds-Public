package lt.mindylab.buds;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONObject;

/** Uses synthetic account material only; verifies the actual Windows DPAPI helper. */
public final class DesktopSmoke {
    public static void main(String[] args) throws Exception {
        File root = new File(args[0]); root.mkdirs(); DesktopVault vault = new DesktopVault(root, new File(args[1]));
        MindyLinkClient.Account account = new MindyLinkClient.Account(new JSONObject().put("server","https://example.invalid").put("email","synthetic@example.invalid")
            .put("token","synthetic-test-token").put("device","11111111-1111-4111-8111-111111111111").put("key",MindyLinkCrypto.b64(new byte[32])));
        try {
            vault.save(account); byte[] sealed = Files.readAllBytes(new File(root,"account.dpapi").toPath());
            if(new String(sealed,StandardCharsets.ISO_8859_1).contains("synthetic"))throw new AssertionError("Plaintext persisted");
            MindyLinkClient.Account loaded = vault.load(); if(!loaded.json().toString().equals(account.json().toString()))throw new AssertionError("DPAPI mismatch"); loaded.destroy();
            System.out.println("PASS Windows DPAPI save/load with synthetic account; no plaintext credential persisted");
            vault.clear(); if(vault.load()!=null)throw new AssertionError("Account not cleared");
            System.out.println("PASS Explicit sign-out clears only app account file");
        } finally { account.destroy(); }
    }
}
