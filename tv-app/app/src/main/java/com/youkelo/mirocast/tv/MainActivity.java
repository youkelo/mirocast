package com.youkelo.mirocast.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends AppCompatActivity {

    private LicenseManager licenseManager;
    private TextView tvTierBadge;
    private TextView tvLocalIp;
    private TextView tvDeviceId;
    private EditText etPhoneIp;
    private Button btnPreset;
    private Button btnFps;
    private Button btnAudioToggle;
    private Button btnActivatePro;

    private String selectedPreset = "720p"; // 720p | 1080p | 4k
    private String selectedFps = "unlimited"; // unlimited | 90 | 60
    private boolean audioEnabled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        licenseManager = new LicenseManager(this);

        tvTierBadge = findViewById(R.id.tv_tier_badge);
        tvLocalIp = findViewById(R.id.tv_local_ip);
        tvDeviceId = findViewById(R.id.tv_device_id);
        etPhoneIp = findViewById(R.id.et_phone_ip);
        btnPreset = findViewById(R.id.btn_preset);
        btnFps = findViewById(R.id.btn_fps);
        btnAudioToggle = findViewById(R.id.btn_audio_toggle);
        btnActivatePro = findViewById(R.id.btn_activate_pro);
        Button btnConnect = findViewById(R.id.btn_connect_mirror);

        String lastIp = licenseManager.getLastPhoneIp();
        if (!lastIp.isEmpty()) {
            etPhoneIp.setText(lastIp);
        }

        String localIp = getLocalIpv4();
        tvLocalIp.setText(localIp.isEmpty() ? "TV IP: Not connected" : "TV IP: " + localIp);
        tvDeviceId.setText("Device ID: " + licenseManager.getDeviceId());

        refreshTierUi();

        btnPreset.setOnClickListener(v -> {
            if (!licenseManager.isPro()) {
                Toast.makeText(this, "1080p / 4K requires MiroCast Pro", Toast.LENGTH_SHORT).show();
                showActivateDialog();
                return;
            }
            if ("720p".equals(selectedPreset)) selectedPreset = "1080p";
            else if ("1080p".equals(selectedPreset)) selectedPreset = "4k";
            else selectedPreset = "720p";
            refreshTierUi();
        });

        btnFps.setOnClickListener(v -> {
            if (!licenseManager.isPro()) {
                Toast.makeText(this, "90 FPS / Unlimited requires MiroCast Pro", Toast.LENGTH_SHORT).show();
                showActivateDialog();
                return;
            }
            if ("unlimited".equals(selectedFps)) selectedFps = "90";
            else if ("90".equals(selectedFps)) selectedFps = "60";
            else selectedFps = "unlimited";
            refreshTierUi();
        });

        btnAudioToggle.setOnClickListener(v -> {
            if (!licenseManager.isPro()) {
                Toast.makeText(this, "Audio forwarding requires MiroCast Pro", Toast.LENGTH_SHORT).show();
                showActivateDialog();
                return;
            }
            audioEnabled = !audioEnabled;
            refreshTierUi();
        });

        btnActivatePro.setOnClickListener(v -> showActivateDialog());

        btnConnect.setOnClickListener(v -> {
            String phoneIp = etPhoneIp.getText().toString().trim().replace(":5555", "");
            if (phoneIp.isEmpty()) {
                Toast.makeText(this, "Enter the phone IP address first", Toast.LENGTH_SHORT).show();
                etPhoneIp.requestFocus();
                return;
            }
            licenseManager.setLastPhoneIp(phoneIp);

            Intent intent = new Intent(this, MirrorActivity.class);
            intent.putExtra("phone_ip", phoneIp);
            intent.putExtra("preset", licenseManager.isPro() ? selectedPreset : "720p");
            intent.putExtra("fps", licenseManager.isPro() ? selectedFps : "30");
            intent.putExtra("audio", licenseManager.isPro() && audioEnabled);
            startActivity(intent);
        });
    }

    private void refreshTierUi() {
        boolean isPro = licenseManager.isPro();
        if (isPro) {
            tvTierBadge.setText("PRO ⭐");
            tvTierBadge.setTextColor(0xFF818CF8);
            btnActivatePro.setText("Pro Active ⭐");
            if ("720p".equals(selectedPreset)) selectedPreset = "1080p";
            btnPreset.setText("Res: " + selectedPreset.toUpperCase());
            btnFps.setText("unlimited".equals(selectedFps) ? "FPS: Unlimited" : "FPS: " + selectedFps);
            btnAudioToggle.setText("Audio: " + (audioEnabled ? "ON" : "OFF"));
        } else {
            tvTierBadge.setText("FREE (15m)");
            tvTierBadge.setTextColor(0xFF94A3B8);
            btnActivatePro.setText("Activate Pro");
            selectedPreset = "720p";
            btnPreset.setText("720p (Free)");
            btnFps.setText("FPS: 30 (Free)");
            audioEnabled = false;
            btnAudioToggle.setText("Audio: OFF (Pro)");
        }
    }

    private void showActivateDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("MIRO-XXXX-XXXX-XXXX-XXXX");

        new AlertDialog.Builder(this)
                .setTitle("Activate MiroCast Pro")
                .setMessage("Device ID: " + licenseManager.getDeviceId()
                        + "\n\nGet your Pro key at mirrorcast.pages.dev\nSupport: ey.eloued@gmail.com")
                .setView(input)
                .setPositiveButton("Activate", (dialog, which) -> {
                    String key = input.getText().toString().trim();
                    if (licenseManager.activate(key)) {
                        Toast.makeText(this, "MiroCast Pro Activated!", Toast.LENGTH_LONG).show();
                        refreshTierUi();
                    } else {
                        Toast.makeText(this, "Invalid Pro Key for this Device ID", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String getLocalIpv4() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }
}
