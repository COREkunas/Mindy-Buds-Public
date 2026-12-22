package lt.mindylab.buds;

import java.io.*;
import java.util.*;

/** Read-only Samsung SMEP framing. No arbitrary write or firmware commands. */
public final class BudsWire {
    public static final UUID SMEP = UUID.fromString("f8620674-a1ed-41ab-a8b9-de9ad655729d");
    public static int crc(byte[] data, int start, int length) {
        int crc = 0; for (int i = start; i < start + length; i++) { crc ^= (data[i] & 255) << 8; for (int bit = 0; bit < 8; bit++) crc = ((crc << 1) ^ ((crc & 0x8000) != 0 ? 0x1021 : 0)) & 65535; } return crc;
    }
    public static byte[] readStates() {
        byte[] frame = {(byte) 0xfc, 6, 0, 1, 0x44, 0, 2, 0, 0, (byte) 0xcc}; int crc = crc(frame, 3, 4); frame[7] = (byte) crc; frame[8] = (byte) (crc >> 8); return frame;
    }
    public static final class Status {
        public final String fullName, personalName, instructionMarker; public final int left, right; public final boolean coupled;
        public final Map<Integer, byte[]> properties;
        public final byte[] rawFrame;
        Status(Map<Integer, byte[]> properties) throws Exception {
            this(properties, new byte[0]);
        }
        Status(Map<Integer, byte[]> properties, byte[] frame) throws Exception {
            Map<Integer,byte[]> copy = new LinkedHashMap<>();
            for (Map.Entry<Integer,byte[]> entry : properties.entrySet()) copy.put(entry.getKey(),entry.getValue().clone());
            this.properties = Collections.unmodifiableMap(copy); rawFrame = frame.clone();
            fullName = text(properties.get(547)); personalName = text(properties.get(550)); instructionMarker = text(properties.get(0x7f23));
            left = battery(properties.get(520)); right = battery(properties.get(521)); byte[] pair = properties.get(514); coupled = pair != null && pair.length == 1 && pair[0] == 1;
            Checks.require(!fullName.isEmpty() || !personalName.isEmpty(), AppText.t("Earbuds didn’t return a name.","Ausinės negrąžino pavadinimo."));
            if (properties.containsKey(0x7f24)) {
                Checks.require(properties.get(0x7f24).length == 16 && !properties.containsKey(547) && !properties.containsKey(0x7f23), AppText.t("Ambiguous R005 diagnostic marker.","Neaiški R005 diagnostikos žyma."));
                Checks.require((properties.get(0x7f24)[4] & 255) <= 1, AppText.t("Unknown SCO readiness value.","Nežinoma SCO parengties reikšmė."));
            }
            if (properties.containsKey(0x7f25) || properties.containsKey(0x7f26) || properties.containsKey(0x7f27)) {
                Checks.require(length(properties,0x7f25)==7 && length(properties,0x7f26)==9 && length(properties,0x7f27)==16
                    && !properties.containsKey(0x218) && !properties.containsKey(0x222) && !properties.containsKey(0x223)
                    && !properties.containsKey(0x7f23) && !properties.containsKey(0x7f24), AppText.t("Incomplete or ambiguous R006 diagnostics.","Neaiškios arba nepilnos R006 diagnostikos žymos."));
            }
            if(properties.containsKey(0x7f28)||properties.containsKey(0x7f29)||properties.containsKey(0x7f2a)){
                Checks.require(length(properties,0x7f28)==7&&length(properties,0x7f29)==9&&length(properties,0x7f2a)==16
                    &&!properties.containsKey(0x218)&&!properties.containsKey(0x222)&&!properties.containsKey(0x223)
                    &&!properties.containsKey(0x7f23)&&!properties.containsKey(0x7f24)&&!properties.containsKey(0x7f25)
                    &&!properties.containsKey(0x7f26)&&!properties.containsKey(0x7f27),AppText.t("Incomplete or ambiguous R007 diagnostics.","Neaiškios arba nepilnos R007 diagnostikos žymos."));
            }
        }
        private static int length(Map<Integer,byte[]> p,int tag){return p.containsKey(tag)?p.get(tag).length:-1;}
        public boolean hasDataProbe() { return fullName.equals("Galaxy Buds4 PrX"); }
        public boolean hasInstructionProbe() { return !properties.containsKey(547) && instructionMarker.equals("Galaxy Buds4 Pro"); }
        public boolean hasScoStateProbe(){return properties.containsKey(0x7f24);}
        public boolean hasLeStateProbe(){return properties.containsKey(0x7f25);}
        public boolean hasScoBufferProbe(){return properties.containsKey(0x7f28);}
        public Map<String,Object> audioState(){
            Map<String,Object> state=new LinkedHashMap<>();
            state.put("diagnostic_pcm_export",false);
            if(hasScoStateProbe()){
                byte[] p=properties.get(0x7f24);state.put("profile","audio-state-R005");
                state.put("ready",p[4]!=0);state.put("sample_rate_hz",u32(p,8));
                state.put("shared_buffer_pointer",pointer(p,0));state.put("tx_ramp_handle",u32(p,12));
                state.put("raw_hex",hex(p));
            }else if(hasLeStateProbe()){
                byte[] a=properties.get(0x7f25),b=properties.get(0x7f26),c=properties.get(0x7f27);
                state.put("profile","le-state-R006");state.put("sample_rate_hz",u32(a,0));
                state.put("channels",b[0]&255);state.put("bits",b[1]&255);
                state.put("handler_pointer",pointer(c,4));state.put("dma_buffer_pointer",pointer(c,8));state.put("dma_buffer_bytes",u32(c,12));
                state.put("active_stream_confirmed",false);
            }else if(hasScoBufferProbe()){
                byte[] tx=properties.get(0x7f28),mic=properties.get(0x7f29),speaker=properties.get(0x7f2a);
                state.put("profile","sco-buffers-R007");state.put("processed_tx_buffer_pointer",pointer(tx,0));
                state.put("btpcm_playback_dma_bytes",u32(mic,0));state.put("mic_capture_dma_pointer",pointer(mic,4));
                state.put("speaker_playback_dma_pointer",pointer(speaker,0));state.put("speaker_playback_dma_bytes",u32(speaker,12));
                state.put("playback_ramp_handle",u32(speaker,4));state.put("active_stream_confirmed",false);
                state.put("descriptors_may_be_stale",true);
            }else state.put("profile","no_audio_state_probe");
            return state;
        }
        public String describe() {
            return personalName + "\n" + fullName + AppText.t("\nLeft ","\nKairė ") + percent(left) + AppText.t(" · Right "," · Dešinė ") + percent(right) + "\n" + (coupled ? AppText.t("Both earbuds paired","Abi ausinės susietos") : AppText.t("Connection to both earbuds unconfirmed","Abiejų ausinių ryšys nepatvirtintas"))
                + (hasDataProbe() ? AppText.t("\nD003 data patch detected","\nD003 duomenų pataisa aptikta") : "")
                + (hasInstructionProbe() ? AppText.t("\nI004 response detected","\nI004 instrukcijos atsakymo žyma aptikta") : "")
                + (hasScoStateProbe() ? "\nR005 · SCO " + u32(properties.get(0x7f24),8) + AppText.t(" Hz · Ready "," Hz · parengtis ") + (properties.get(0x7f24)[4]!=0?AppText.t("yes","taip"):AppText.t("no","ne")) : "")
                + (hasLeStateProbe() ? AppText.t("\nR006 · LE configuration ","\nR006 · LE konfigūracija ") + u32(properties.get(0x7f25),0) + AppText.t(" Hz (may persist after the stream ends)"," Hz (gali būti išlikusi po srauto uždarymo)") : "")
                + (hasScoBufferProbe() ? AppText.t("\nR007 · Audio buffer status received","\nR007 · garso buferių būsenos gautos") : "")
                + AppText.t("\nCall audio export not yet confirmed.","\nSkambučio garso eksportas dar nepatvirtintas.");
        }
        private static String percent(int n) { return n < 0 ? "–" : n + "%"; }
    }
    private static String text(byte[] data) throws Exception { return data == null ? "" : Checks.utf8(data).replace("\0", ""); }
    public static String hex(byte[] data){StringBuilder out=new StringBuilder(data.length*2);for(byte b:data)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}
    private static long u32(byte[] p,int at){return (p[at]&255L)|((p[at+1]&255L)<<8)|((p[at+2]&255L)<<16)|((p[at+3]&255L)<<24);}
    private static String pointer(byte[] p,int at){return String.format(Locale.ROOT,"0x%08x",u32(p,at));}
    private static int battery(byte[] data) { return data != null && data.length == 1 && (data[0] & 255) <= 100 ? data[0] & 255 : -1; }
    public static Status read(InputStream input) throws Exception {
        int discarded = 0;
        while (discarded < 65536) {
            Checks.cancelled(); int marker = input.read(); if (marker < 0) throw new EOFException(AppText.t("Earbud connection closed.","Ausinių ryšys uždarytas.")); if (marker != 0xfc) { discarded++; continue; }
            int lo = input.read(), hi = input.read(); Checks.require(lo >= 0 && hi >= 0, AppText.t("Truncated SMEP header.","Nukirsta SMEP antraštė.")); int header = lo | hi << 8, size = header & 1023;
            Checks.require(size >= 3 && size <= 1023, AppText.t("Invalid SMEP length.","Netinkamas SMEP ilgis.")); byte[] body = new byte[size + 1]; new DataInputStream(input).readFully(body); discarded += size + 4;
            Checks.require((body[size] & 255) == 0xcc && crc(body, 0, size - 2) == ((body[size - 2] & 255) | (body[size - 1] & 255) << 8), AppText.t("SMEP checksum mismatch.","Nesutampa SMEP kontrolinė suma."));
            if (body[0] != 1 || size < 6 || body[1] != 0x44 || body[2] != 0 || body[3] != 2) continue;
            Checks.require((header & 0x2000) == 0, AppText.t("Fragmented SMEP response unsupported.","Suskaidytas SMEP atsakymas nepalaikomas."));
            Map<Integer, byte[]> properties = new LinkedHashMap<>(); int at = 4;
            while (at < size - 2) {
                Checks.require(at + 3 <= size - 2, AppText.t("Truncated SMEP property header.","Nukirsta SMEP savybės antraštė.")); int id = (body[at] & 255) | (body[at + 1] & 255) << 8, length = body[at + 2] & 255; at += 3;
                Checks.require(at + length <= size - 2 && !properties.containsKey(id), AppText.t("Truncated or duplicate SMEP property.","Nukirsta arba pasikartojanti SMEP savybė."));
                properties.put(id, Arrays.copyOfRange(body, at, at + length)); at += length;
            }
            byte[] raw=new byte[size+4];raw[0]=(byte)marker;raw[1]=(byte)lo;raw[2]=(byte)hi;System.arraycopy(body,0,raw,3,body.length);
            return new Status(properties,raw);
        }
        throw new IOException(AppText.t("Incomplete earbud status response.","Negautas pilnas ausinių būsenos atsakymas."));
    }
}
