import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import java.io.FileOutputStream;

/** Proof-of-concept: can a shell-UID (adb/Shizuku) process record audio without FGS notification? */
public class TestRecorder {
    public static void main(String[] args) throws Exception {
        int sr = 16000;
        int min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int src = 199; // AudioSource.HOTWORD (hidden constant; shell UID has CAPTURE_AUDIO_HOTWORD)
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, 6400));
            System.out.println("HOTWORD rec state=" + rec.getState() + " src=" + src);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                rec = null;
            }
        } catch (Throwable t) {
            System.out.println("HOTWORD fail " + t);
        }
        if (rec == null) {
            src = MediaRecorder.AudioSource.VOICE_RECOGNITION;
            rec = new AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, 6400));
            System.out.println("VOICE_RECOGNITION rec state=" + rec.getState() + " src=" + src);
        }
        System.out.println("uid=" + Process.myUid());
        rec.startRecording();
        byte[] buf = new byte[3200];
        int total = 0;
        long t0 = System.currentTimeMillis();
        FileOutputStream fos = new FileOutputStream("/data/local/tmp/shellrec.pcm");
        while (System.currentTimeMillis() - t0 < 2000) {
            int n = rec.read(buf, 0, buf.length);
            if (n > 0) {
                total += n;
                fos.write(buf, 0, n);
                if (total % 16000 < 3200) {
                    double sum = 0;
                    for (int i = 0; i + 1 < n; i += 2) {
                        short s = (short) ((buf[i + 1] << 8) | (buf[i] & 0xff));
                        sum += s * (double) s;
                    }
                    System.out.println("read " + total + " rms=" + Math.sqrt(sum / (n / 2)));
                }
            }
        }
        rec.stop();
        rec.release();
        fos.close();
        System.out.println("done bytes=" + total);
    }
}
