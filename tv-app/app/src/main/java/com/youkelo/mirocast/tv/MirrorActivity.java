package com.youkelo.mirocast.tv;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

public class MirrorActivity extends AppCompatActivity implements SurfaceHolder.Callback {

    private SurfaceView surfaceView;
    private TextView tvStatus;
    private ScrcpyDecoder decoder;
    private AdbWifiClient adbClient;
    private LicenseManager licenseManager;

    private String phoneIp;
    private String preset;
    private String fps;
    private boolean audioEnabled;
    private volatile boolean active = true;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int remainingFreeSeconds = LicenseManager.FREE_SESSION_LIMIT_SECONDS;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setContentView(R.layout.activity_mirror);

        licenseManager = new LicenseManager(this);
        phoneIp = getIntent().getStringExtra("phone_ip");
        preset = getIntent().getStringExtra("preset");
        fps = getIntent().getStringExtra("fps");
        audioEnabled = getIntent().getBooleanExtra("audio", false);

        surfaceView = findViewById(R.id.mirror_surface);
        tvStatus = findViewById(R.id.tv_mirror_status);
        Button btnDisconnect = findViewById(R.id.btn_disconnect);

        btnDisconnect.setOnClickListener(v -> finish());
        surfaceView.getHolder().addCallback(this);

        if (!licenseManager.isPro()) {
            startFreeTimer();
        }
    }

    private void startFreeTimer() {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!active) return;
                remainingFreeSeconds--;
                int mins = remainingFreeSeconds / 60;
                int secs = remainingFreeSeconds % 60;
                tvStatus.setText(String.format(Locale.US, "FREE %02d:%02d", mins, secs));
                if (remainingFreeSeconds <= 0) {
                    Toast.makeText(MirrorActivity.this,
                            "15-minute Free session ended. Reconnect or upgrade to Pro!",
                            Toast.LENGTH_LONG).show();
                    finish();
                    return;
                }
                mainHandler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        new Thread(() -> startReceiver(holder)).start();
    }

    private void startReceiver(SurfaceHolder holder) {
        adbClient = new AdbWifiClient(this);
        decoder = new ScrcpyDecoder();
        try {
            updateStatus("Connecting ADB " + phoneIp + ":5555...");
            adbClient.connect(phoneIp, 5555);

            updateStatus("Pushing scrcpy-server...");
            adbClient.pushAsset("scrcpy-server", "/data/local/tmp/scrcpy-server.jar");

            int maxSize = "4k".equals(preset) ? 3840 : ("1080p".equals(preset) ? 1920 : 1280);
            String fpsArg = ("90".equals(fps) || "60".equals(fps) || "30".equals(fps)) ? (" max_fps=" + fps) : "";
            String cmd = "CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / com.genymobile.scrcpy.Server 5.1 "
                    + "tunnel_forward=true max_size=" + maxSize + fpsArg
                    + " audio=" + audioEnabled + " control=true send_device_meta=true send_frame_meta=true";

            updateStatus("Launching stream...");
            adbClient.openShellAsync(cmd);
            Thread.sleep(900);

            int[] streamIds = adbClient.openLocalAbstract("scrcpy");
            int videoLocalId = streamIds[0];
            int remoteId = streamIds[1];
            decoder.start(holder.getSurface(), maxSize, maxSize);
            updateStatus(licenseManager.isPro() ? "PRO • " + preset.toUpperCase() : "FREE 720p");

            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            boolean parsedDeviceMeta = false;
            boolean parsedCodecMeta = false;

            while (active) {
                byte[] chunk = adbClient.readStreamChunk(videoLocalId, remoteId);
                if (chunk == null) break;
                buffer.write(chunk);

                byte[] all = buffer.toByteArray();
                int offset = 0;

                if (!parsedDeviceMeta && all.length - offset >= 64) {
                    offset += 64; // device name
                    parsedDeviceMeta = true;
                }
                if (parsedDeviceMeta && !parsedCodecMeta && all.length - offset >= 12) {
                    offset += 12; // codec_id (4) + width (4) + height (4)
                    parsedCodecMeta = true;
                }
                while (parsedCodecMeta && all.length - offset >= 12) {
                    ByteBuffer hdr = ByteBuffer.wrap(all, offset, 12).order(ByteOrder.BIG_ENDIAN);
                    long ptsFlags = hdr.getLong();
                    int pktSize = hdr.getInt();
                    if (all.length - offset - 12 < pktSize) break;
                    offset += 12;
                    byte[] nal = new byte[pktSize];
                    System.arraycopy(all, offset, nal, 0, pktSize);
                    offset += pktSize;
                    boolean isConfig = (ptsFlags & (1L << 63)) != 0;
                    decoder.feedNalUnit(nal, ptsFlags & 0x3FFFFFFFFFFFFFFFL, isConfig);
                }

                if (offset > 0) {
                    ByteArrayOutputStream rem = new ByteArrayOutputStream();
                    rem.write(all, offset, all.length - offset);
                    buffer = rem;
                }
            }
        } catch (Exception e) {
            updateStatus("Error: " + e.getMessage());
        }
    }

    private void updateStatus(String msg) {
        mainHandler.post(() -> {
            if (active && (licenseManager.isPro() || msg.startsWith("Error"))) {
                tvStatus.setText(msg);
            }
        });
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        active = false;
    }

    @Override
    protected void onDestroy() {
        active = false;
        if (decoder != null) decoder.stop();
        if (adbClient != null) adbClient.close();
        super.onDestroy();
    }
}
