package com.youkelo.mirocast.tv;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Hardware-accelerated H.264 MediaCodec decoder for scrcpy video packets.
 */
public class ScrcpyDecoder {

    private MediaCodec codec;
    private volatile boolean running = false;

    public void start(Surface surface, int width, int height) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, surface, null, 0);
        codec.start();
        running = true;
    }

    public void feedNalUnit(byte[] data, long ptsUs, boolean isConfig) {
        if (!running || codec == null || data == null || data.length == 0) return;
        try {
            int inIdx = codec.dequeueInputBuffer(10_000);
            if (inIdx >= 0) {
                ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                if (inBuf != null) {
                    inBuf.clear();
                    inBuf.put(data, 0, Math.min(data.length, inBuf.capacity()));
                    int flags = isConfig ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0;
                    codec.queueInputBuffer(inIdx, 0, Math.min(data.length, inBuf.capacity()), ptsUs, flags);
                }
            }

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int outIdx = codec.dequeueOutputBuffer(info, 0);
            while (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true);
                outIdx = codec.dequeueOutputBuffer(info, 0);
            }
        } catch (IllegalStateException ignored) {
        }
    }

    public void stop() {
        running = false;
        if (codec != null) {
            try {
                codec.stop();
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
    }
}
