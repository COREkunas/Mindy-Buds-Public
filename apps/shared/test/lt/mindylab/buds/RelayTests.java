package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import okhttp3.*;
import okio.ByteString;
import org.json.*;

/** Exercises the production WebSocket client, including encrypted request/reply framing. */
final class RelayTests {
    static final String DEVICE = "11111111-1111-4111-8111-111111111111", HOST = "22222222-2222-4222-8222-222222222222";
    static MindyLinkClient.Account account() throws Exception {
        return new MindyLinkClient.Account(new JSONObject().put("server","https://example.invalid").put("email","synthetic@example.invalid")
            .put("token","synthetic-token").put("device",DEVICE).put("key",MindyLinkCrypto.b64(new byte[32])));
    }
    static final class FakeSocket implements WebSocket, WebSocket.Factory {
        Request request; WebSocketListener listener; final CoreTests.MockForge forge = new CoreTests.MockForge(); String fault = ""; int sent;
        public WebSocket newWebSocket(Request request, WebSocketListener listener) {
            this.request = request; this.listener = listener;
            CoreTests.check("Bearer synthetic-token".equals(request.header("Authorization")) && "2".equals(request.header("X-MindyLink-Protocol-Version"))
                && DEVICE.equals(request.header("X-MindyLink-Device-Id")) && request.url().toString().equals("https://example.invalid/relay"));
            listener.onOpen(this,new Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(101).message("Switching Protocols").build()); return this;
        }
        public Request request() { return request; }
        public long queueSize() { return 0; }
        public boolean send(ByteString data) { throw new AssertionError("Unexpected binary frame"); }
        public boolean close(int code,String reason) { return true; }
        public void cancel() {}
        public boolean send(String text) {
            try {
                sent++; JSONObject frame = new JSONObject(text), encrypted = frame.getJSONObject("payload");
                CoreTests.check(frame.getString("fromDeviceId").equals(DEVICE) && frame.getString("toDeviceId").equals(HOST)
                    && frame.getBoolean("encrypted") && frame.getString("channel").equals("forge-control") && !text.contains("transcription."));
                byte[] plain = MindyLinkCrypto.crypt(false,new byte[32],Checks.base64(encrypted.getString("nonceBase64"),12),
                    MindyLinkCrypto.aad(frame.getString("id"),DEVICE,HOST,frame.getLong("sentAt")),Checks.base64(encrypted.getString("ciphertextBase64"),200000));
                JSONObject rpc = new JSONObject(Checks.utf8(plain)); CoreTests.check(rpc.getString("kind").equals("forge.request"));
                JSONObject reply = forge.call(HOST,rpc.getString("operation"),rpc.getJSONObject("body"));
                String envelope = UUID.randomUUID().toString(); long at=System.currentTimeMillis(); if(fault.equals("stale"))at-=700000;
                String recipient=fault.equals("recipient")?HOST:DEVICE; byte[] nonce=new byte[12]; Arrays.fill(nonce,(byte)sent);
                JSONObject event=new JSONObject().put("kind","forge.event").put("requestId",fault.equals("request")?"wrong-request":rpc.getString("requestId")).put("event","completed").put("body",reply);
                byte[] cipher=MindyLinkCrypto.crypt(true,new byte[32],nonce,MindyLinkCrypto.aad(envelope,HOST,recipient,at),event.toString().getBytes(StandardCharsets.UTF_8));
                if(fault.equals("cipher"))cipher[0]^=1;
                JSONObject response=new JSONObject().put("type","relay").put("id",envelope).put("fromDeviceId",HOST).put("toDeviceId",recipient).put("channel","forge-control").put("sentAt",at).put("encrypted",true)
                    .put("payload",new JSONObject().put("version",1).put("algorithm","A256GCM").put("nonceBase64",MindyLinkCrypto.b64(nonce)).put("ciphertextBase64",MindyLinkCrypto.b64(cipher)));
                listener.onMessage(this,response.toString()); return true;
            } catch(Exception e) { listener.onFailure(this,e,null); return false; }
        }
    }
    static void run() throws Exception {
        CoreTests.test("Production encrypted relay completes multi-chunk Forge transfer",()->{
            FakeSocket socket=new FakeSocket(); MindyLinkClient.Account account=account();
            try(MindyLinkClient client=new MindyLinkClient(account,socket,500)) {
                RecordingLibrary.Recording r=CoreTests.importRecording("encrypted-relay",40000);
                ForgeUpload.Result result=new ForgeUpload(client,(s,p)->{},()->{},0).send(r,account.scope(HOST),HOST,"call");
                CoreTests.check(result.phase.equals("completed")&&socket.forge.chunks==2&&socket.sent>=6);
            } finally { account.destroy(); }
        });
        for(String fault:Arrays.asList("stale","recipient","cipher","request")) CoreTests.test("Relay rejects "+fault+" response",()->{
            FakeSocket socket=new FakeSocket();socket.fault=fault;MindyLinkClient.Account account=account();
            try(MindyLinkClient client=new MindyLinkClient(account,socket,80)){CoreTests.rejects(()->client.call(HOST,"transcription.capabilities",new JSONObject()));}
            finally{account.destroy();}
        });
        CoreTests.test("Relay refuses arbitrary Forge operations before connection",()->{
            FakeSocket socket=new FakeSocket();MindyLinkClient.Account account=account();
            try(MindyLinkClient client=new MindyLinkClient(account,socket,80)){CoreTests.rejects(()->client.call(HOST,"chat.send",new JSONObject()));CoreTests.check(socket.sent==0&&socket.request==null);}
            finally{account.destroy();}
        });
    }
}
