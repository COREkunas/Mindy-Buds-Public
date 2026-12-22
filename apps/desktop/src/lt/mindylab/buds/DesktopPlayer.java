package lt.mindylab.buds;

import java.io.*;
import javax.sound.sampled.*;

/** Streaming playback: long recordings are never loaded into a Clip. */
final class DesktopPlayer {
    private static final class Playback { volatile SourceDataLine line; volatile boolean stopped; Thread worker; }
    private Playback current;
    synchronized void play(File wav, Runnable done, java.util.function.Consumer<String> error) {
        stop(); final Playback playback = new Playback(); current = playback;
        playback.worker = new Thread(() -> {
            try (AudioInputStream input = AudioSystem.getAudioInputStream(wav)) {
                AudioFormat format = input.getFormat(); SourceDataLine output = AudioSystem.getSourceDataLine(format);
                synchronized (DesktopPlayer.this) { if (playback.stopped) return; playback.line = output; output.open(format, 16000); output.start(); }
                byte[] bytes = new byte[8192]; int n;
                while (!playback.stopped && (n = input.read(bytes)) != -1) {
                    int at = 0; while (!playback.stopped && at < n) { int written = output.write(bytes, at, n - at); if (written <= 0) break; at += written; }
                }
                if (!playback.stopped) output.drain();
            } catch (Exception failure) { if (!playback.stopped) error.accept("Nepavyko paleisti įrašo per pasirinktą Windows garso išvestį."); }
            finally { synchronized (DesktopPlayer.this) { if (playback.line != null) { playback.line.close(); playback.line = null; } if (current == playback) { current = null; done.run(); } } }
        }, "Buds-playback"); playback.worker.setDaemon(true); playback.worker.start();
    }
    synchronized void stop() { Playback p = current; if (p == null) return; p.stopped = true; if (p.line != null) { p.line.stop(); p.line.close(); p.line = null; } if (p.worker != null) p.worker.interrupt(); current = null; }
}
