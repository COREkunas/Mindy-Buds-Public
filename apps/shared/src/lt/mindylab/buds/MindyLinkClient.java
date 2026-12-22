package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;
import org.json.*;

/** Explicit encrypted requests to one selected Forge. Closing interrupts pending IO. */
public final class MindyLinkClient implements AutoCloseable, ForgeUpload.Rpc {
    public static final class Account {
        public final String server, email, token, device;
        final byte[] key;
        public Account(JSONObject j) throws Exception {
            server = MindyLinkCrypto.server(j.getString("server")); email = MindyLinkCrypto.email(j.getString("email"));
            token = j.getString("token"); device = j.getString("device"); key = Checks.base64(j.getString("key"), 32);
            Checks.require(key.length == 32 && !token.isEmpty() && token.length() <= 16384 && !device.isEmpty() && device.length() <= 200, AppText.t("Invalid saved account.","Netinkama išsaugota paskyra."));
        }
        public JSONObject json() throws Exception {
            return new JSONObject().put("server", server).put("email", email).put("token", token).put("device", device).put("key", MindyLinkCrypto.b64(key));
        }
        public String scope(String forge) throws Exception {
            return Checks.sha((server + "\0" + email + "\0" + device + "\0" + forge).getBytes(StandardCharsets.UTF_8));
        }
        public void destroy() { Arrays.fill(key, (byte) 0); }
    }
    private final Account account;
    private final OkHttpClient http;
    private final WebSocket.Factory socketFactory;
    private final long timeoutMillis;
    private final Object state = new Object();
    private volatile WebSocket socket;
    private volatile CompletableFuture<Boolean> ready;
    private volatile Pending pending;
    private volatile boolean closed;
    private final LinkedHashSet<String> seen = new LinkedHashSet<>();
    private static final Set<String> OPERATIONS = new HashSet<>(Arrays.asList("transcription.capabilities", "transcription.begin", "transcription.chunk", "transcription.commit", "transcription.status", "transcription.result"));
    private static final class Pending {
        final String request, envelope, host; final CompletableFuture<JSONObject> result = new CompletableFuture<>();
        Pending(String request, String envelope, String host) { this.request = request; this.envelope = envelope; this.host = host; }
    }
    public MindyLinkClient(Account account) { this(account, null, 45000); }
    MindyLinkClient(Account account, WebSocket.Factory factory, long timeoutMillis) {
        this.account = account; http = client(); socketFactory = factory == null ? http : factory; this.timeoutMillis = timeoutMillis;
    }
    private static OkHttpClient client() {
        return new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build();
    }
    private static JSONObject json(Call.Factory calls, String server, String path, JSONObject body, String token, LoginAttempt attempt) throws Exception {
        Request.Builder request = new Request.Builder().url(MindyLinkCrypto.server(server) + path).header("Accept", "application/json").header("X-MindyLink-Protocol-Version", "2");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.post(RequestBody.create(body.toString(), MediaType.get("application/json")));
        Call call = calls.newCall(request.build()); if (attempt != null) attempt.attach(call);
        try (Response response = call.execute()) {
            if (attempt != null) attempt.check();
            Checks.require(response.isSuccessful(), "MindyLink HTTP " + response.code() + AppText.t(". Check your account and device approval.",". Patikrinkite paskyrą ir įrenginio patvirtinimą."));
            Checks.require(response.body() != null, AppText.t("Empty server response.","Tuščias serverio atsakymas."));
            return new JSONObject(Checks.utf8(Checks.readBounded(response.body().byteStream(), 1024 * 1024)));
        } finally { if (attempt != null) attempt.detach(call); }
    }
    public static final class LoginAttempt implements AutoCloseable {
        private final OkHttpClient http = client(); private Call current; private boolean cancelled, used;
        synchronized void check() throws IOException { Checks.cancelled(); Checks.require(!cancelled, AppText.t("Sign-in canceled.","Prisijungimas sustabdytas.")); }
        synchronized void attach(Call call) throws IOException { check(); current = call; }
        synchronized void detach(Call call) { if (current == call) current = null; }
        public Account login(String server, String email, char[] password, String identity, boolean android) throws Exception {
            byte[] auth = null, key = null;
            try {
                synchronized (this) { check(); Checks.require(!used, AppText.t("Start a new sign-in.","Pradėkite naują prisijungimą.")); used = true; }
                server = MindyLinkCrypto.server(server); email = MindyLinkCrypto.email(email); Checks.id(identity);
                Checks.require(password.length > 0 && password.length <= 1024, AppText.t("Enter your MindyLink password.","Įveskite MindyLink slaptažodį."));
                auth = MindyLinkCrypto.derive(password, email, "auth"); check(); key = MindyLinkCrypto.derive(password, email, "e2e"); check();
                String token = json(http, server, "/api/v1/auth/login", new JSONObject().put("email", email).put("password", MindyLinkCrypto.b64(auth)).put("displayName", "Mindy Buds"), null, this).getString("token");
                JSONObject device = json(http, server, "/api/v1/devices/register", new JSONObject().put("deviceId", identity)
                    // MindyLink v2 calls all request-only clients "android";
                    // its accepted roles do not include a desktop-client role.
                    .put("name", android ? "Mindy Buds · Android" : "Mindy Buds · Windows").put("role", "android")
                    .put("capabilities", new JSONArray(Arrays.asList("model.client", "forge-control.foundation", "pendant.transcription.v1"))), token, this).getJSONObject("device");
                check(); return new Account(new JSONObject().put("server", server).put("email", email).put("token", token).put("device", device.getString("id")).put("key", MindyLinkCrypto.b64(key)));
            } finally { Arrays.fill(password, '\0'); if (auth != null) Arrays.fill(auth, (byte) 0); if (key != null) Arrays.fill(key, (byte) 0); }
        }
        @Override public void close() { synchronized (this) { cancelled = true; if (current != null) current.cancel(); } release(http); }
    }
    public JSONArray devices() throws Exception {
        Checks.require(!closed, AppText.t("Connection closed.","Ryšys uždarytas.")); JSONArray devices = json(http, account.server, "/api/v1/devices", null, account.token, null).getJSONArray("devices");
        Checks.require(devices.length() <= 1000, AppText.t("Too many devices.","Per daug įrenginių.")); return devices;
    }
    @Override public synchronized JSONObject call(String host, String operation, JSONObject body) throws Exception {
        Checks.cancelled(); Checks.require(!closed && host != null && !host.isEmpty() && host.length() <= 200 && !host.equals(account.device) && OPERATIONS.contains(operation), AppText.t("Invalid Forge request.","Netinkama Forge užklausa."));
        Pending p = null;
        try {
            connect(); String request = UUID.randomUUID().toString(), envelope = UUID.randomUUID().toString(); long at = System.currentTimeMillis();
            byte[] nonce = new byte[12]; new SecureRandom().nextBytes(nonce);
            byte[] plain = new JSONObject().put("kind", "forge.request").put("requestId", request).put("operation", operation).put("body", body).toString().getBytes(StandardCharsets.UTF_8), cipher;
            try { cipher = MindyLinkCrypto.crypt(true, account.key, nonce, MindyLinkCrypto.aad(envelope, account.device, host, at), plain); }
            finally { Arrays.fill(plain, (byte) 0); }
            JSONObject frame = new JSONObject().put("type", "relay").put("id", envelope).put("fromDeviceId", account.device).put("toDeviceId", host)
                .put("channel", "forge-control").put("sentAt", at).put("encrypted", true).put("payload", new JSONObject().put("version", 1).put("algorithm", "A256GCM").put("nonceBase64", MindyLinkCrypto.b64(nonce)).put("ciphertextBase64", MindyLinkCrypto.b64(cipher)));
            p = new Pending(request, envelope, host);
            synchronized (state) { Checks.require(!closed && socket != null, AppText.t("MindyLink disconnected.","MindyLink atsijungė.")); pending = p; Checks.require(socket.send(frame.toString()), AppText.t("MindyLink transfer interrupted.","MindyLink siuntimas nutrūko.")); }
            return p.result.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); fail(AppText.t("Action canceled.","Veiksmas sustabdytas.")); throw new InterruptedIOException(AppText.t("Action canceled. You can resume the saved transfer.","Veiksmas sustabdytas. Išsaugotą siuntimą galėsite tęsti.")); }
        catch (Exception e) { fail(AppText.t("MindyLink request incomplete.","MindyLink užklausa nebaigta.")); throw new IOException(AppText.t("Forge didn’t respond or rejected the request. Check the computer and device approval. You can resume the saved transfer.","Forge neatsakė arba atmetė užklausą. Patikrinkite pasirinktą PC ir įrenginio patvirtinimą; išsaugotą siuntimą galima tęsti."), e); }
        finally { synchronized (state) { if (pending == p) pending = null; } }
    }
    private void connect() throws Exception {
        CompletableFuture<Boolean> wait;
        synchronized (state) {
            if (socket != null && ready != null && ready.isDone() && !ready.isCompletedExceptionally()) return;
            Checks.require(!closed, AppText.t("Connection closed.","Ryšys uždarytas.")); wait = new CompletableFuture<>(); ready = wait;
            Request request = new Request.Builder().url(account.server.replaceFirst("https://", "wss://") + "/relay")
                .header("Authorization", "Bearer " + account.token).header("X-MindyLink-Device-Id", account.device).header("X-MindyLink-Protocol-Version", "2").build();
            socket = socketFactory.newWebSocket(request, new WebSocketListener() {
                @Override public void onOpen(WebSocket ws, Response r) { synchronized (state) { if (!closed && ready == wait) { socket = ws; wait.complete(true); } else ws.cancel(); } }
                @Override public void onMessage(WebSocket ws, String text) { receive(ws, text); }
                @Override public void onFailure(WebSocket ws, Throwable error, Response r) { synchronized (state) { if (ready == wait) fail(AppText.t("MindyLink connection interrupted.","MindyLink ryšys nutrūko.")); } }
                @Override public void onClosing(WebSocket ws, int code, String reason) { synchronized (state) { if (ready == wait) fail(AppText.t("MindyLink connection closed.","MindyLink ryšys uždarytas.")); } }
            });
        }
        wait.get(Math.min(timeoutMillis, 20000), TimeUnit.MILLISECONDS);
    }
    private void receive(WebSocket ws, String text) {
        Pending p = pending; if (p == null || ws != socket || closed) return;
        try {
            Checks.require(text.length() <= 800000, AppText.t("Response too large.","Atsakymas per didelis.")); JSONObject f = new JSONObject(text);
            if (f.optString("type").equals("relay.error")) { if (f.optString("requestId").equals(p.envelope)) p.result.completeExceptionally(new IOException(AppText.t("Computer unavailable or unapproved.","PC nepasiekiamas arba nepatvirtintas."))); return; }
            if (!f.optString("type").equals("relay") || !f.optString("fromDeviceId").equals(p.host) || !f.optString("channel").equals("forge-control")) return;
            long now = System.currentTimeMillis(), at = f.getLong("sentAt"); String id = f.getString("id");
            Checks.require(f.getBoolean("encrypted") && f.getString("toDeviceId").equals(account.device) && id.length() > 0 && id.length() <= 100 && at >= now - 600000 && at <= now + 600000, AppText.t("Invalid response destination or timestamp.","Netinkamas atsakymo gavėjas arba laikas."));
            JSONObject encrypted = f.getJSONObject("payload"); Checks.require(encrypted.getInt("version") == 1 && encrypted.getString("algorithm").equals("A256GCM"), AppText.t("Invalid encryption.","Netinkamas šifravimas."));
            byte[] plain = MindyLinkCrypto.crypt(false, account.key, Checks.base64(encrypted.getString("nonceBase64"), 12), MindyLinkCrypto.aad(id, p.host, account.device, at), Checks.base64(encrypted.getString("ciphertextBase64"), 512 * 1024)); JSONObject event;
            try { event = new JSONObject(Checks.utf8(plain)); } finally { Arrays.fill(plain, (byte) 0); }
            if (!event.optString("requestId").equals(p.request)) return;
            synchronized (state) {
                if (pending != p || socket != ws) return;
                Checks.require(event.getString("kind").equals("forge.event") && !seen.contains(id), AppText.t("Duplicate or invalid response.","Pakartotas arba netinkamas atsakymas."));
                seen.add(id); if (seen.size() > 4096) seen.remove(seen.iterator().next());
            }
            if (event.getString("event").equals("completed")) p.result.complete(event.getJSONObject("body"));
            else if (event.getString("event").equals("error")) p.result.completeExceptionally(new IOException(AppText.t("Forge rejected the request. Check the Forge version, Kmynas model and available space.","Forge atmetė užklausą. Patikrinkite Forge versiją, Kmynas modelį ir laisvą vietą.")));
        } catch (Exception invalid) { p.result.completeExceptionally(new IOException(AppText.t("Couldn’t verify the encrypted Forge response.","Nepavyko patikrinti šifruoto Forge atsakymo."), invalid)); }
    }
    private void fail(String message) {
        synchronized (state) { if (ready != null) ready.completeExceptionally(new IOException(message)); if (pending != null) pending.result.completeExceptionally(new IOException(message)); if (socket != null) socket.cancel(); socket = null; ready = null; }
    }
    private static void release(OkHttpClient http) {
        Thread cleanup = new Thread(() -> { http.dispatcher().cancelAll(); http.connectionPool().evictAll(); http.dispatcher().executorService().shutdown(); }, "Buds-network-cleanup"); cleanup.setDaemon(true); cleanup.start();
    }
    @Override public void close() { closed = true; fail(AppText.t("Connection closed.","Ryšys uždarytas.")); release(http); }
}
