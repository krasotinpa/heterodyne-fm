package fm.heterodyne.app.audio;

import java.util.function.LongSupplier;
import fm.heterodyne.app.audio.AudioGapProbe.Phase;

/**
 * G2 receive loop. The audio thread reads one URB per call.
 * Frame alignment and byte handling follow G2; no drift compensation.
 */
final class AudioTest {
    static final int RATE = 48000;
    private final int bytesPerFrame;

    final AudioSource source;
    final AudioSink sink;
    volatile boolean stop;
    final byte[] urb = new byte[8 * 312];
    final int decide = RATE * 4 / 10;      // 0.1 s of Module stereo decides the frame offset
    final byte[] pending = new byte[decide + urb.length];
    int have = 0, offset = -1, realigned = -1;
    long badSeen = 0;
    boolean playing = false;
    long bytes = 0, written = 0, sumSq = 0, samples = 0;
    long minBufferedFrames = Long.MAX_VALUE;

    private final LongSupplier nanoTime;
    private final AudioGapProbe probe;
    long readNs, writeNs, framesBeforeWrite;

    AudioTest(AudioSource source, AudioSink sink, LongSupplier nanoTime) {
        this(source, sink, nanoTime, null);
    }

    AudioTest(AudioSource source, AudioSink sink, LongSupplier nanoTime, AudioGapProbe probe) {
        this.probe = probe;
        this.source = source; this.sink = sink;
        this.nanoTime = nanoTime;
        bytesPerFrame = 2 * source.getChannels();
        if (bytesPerFrame == 2) offset = 0; // The PCM ring always supplies whole little-endian mono frames.
    }

    int receive() {
        writeNs = 0;
        framesBeforeWrite = -1;
        if (stop) return 0;
        long readStart = nanoTime.getAsLong();
        if (probe != null) probe.enter(Phase.READ, readStart);
        int n = source.read(urb);
        long readEnd = nanoTime.getAsLong();
        if (probe != null) probe.enter(Phase.PREPARE, readEnd);
        readNs = readEnd - readStart;
        if (n <= 0) return n;
        bytes += n;
        long bad = source.badPackets();
        if (bad != badSeen) { badSeen = bad; offset = bytesPerFrame == 2 ? 0 : -1; have = 0; return n; }   // gap: drop and realign
        System.arraycopy(urb, 0, pending, have, n);
        have += n;
        if (offset < 0) {
            if (have < decide) return n;
            offset = Frames.frameOffset(pending, have);
            realigned++;
            System.arraycopy(pending, offset, pending, 0, have - offset);
            have -= offset;
        }
        int whole = have / bytesPerFrame * bytesPerFrame;
        for (int i = 0; i + 1 < whole; i += 2) { long v = Frames.s16(pending, i); sumSq += v * v; samples++; }
        if (playing) {
            if (probe != null) probe.enter(Phase.BUFFER_BEFORE, nanoTime.getAsLong());
            framesBeforeWrite = sink.bufferedFrames();
            minBufferedFrames = Math.min(minBufferedFrames, framesBeforeWrite);
        }
        long writeStart = nanoTime.getAsLong();
        if (probe != null) probe.enter(Phase.WRITE, writeStart);
        sink.write(pending, 0, whole);
        long writeEnd = nanoTime.getAsLong();
        if (probe != null) probe.enter(Phase.AFTER_WRITE, writeEnd);
        writeNs = writeEnd - writeStart;
        written += whole;
        if (!playing && written >= RATE * bytesPerFrame / 2) { sink.play(); playing = true; }   // 0.5 s prefilled, buffer holds 1 s
        System.arraycopy(pending, whole, pending, 0, have - whole);
        have -= whole;
        return n;
    }
}
