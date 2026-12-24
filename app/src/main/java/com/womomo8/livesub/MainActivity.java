
package com.womomo8.livesub;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.womomo8.livesub.service.LiveSubAudioService;

public final class MainActivity extends Activity {

    private static final int REQUEST_RECORD_AUDIO = 2810;

    private TextView status;

    private boolean waitingForOverlayPermission;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));

        TextView title = new TextView(this);
        title.setText("LiveSub AI");
        title.setTextSize(25);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title);

        Button start = new Button(this);
        start.setText("启动字幕服务");
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("停止字幕服务");
        root.addView(stop);

        status = new TextView(this);
        status.setText("状态：待机");
        status.setTextSize(15);
        root.addView(status);

        setContentView(root);

        start.setOnClickListener(v -> requestAndStart());

        stop.setOnClickListener(v -> {
            Intent intent = new Intent(
                    this,
                    LiveSubAudioService.class
            );
            intent.setAction(LiveSubAudioService.ACTION_STOP);
            startService(intent);
            status.setText("状态：已请求停止");
        });
    }

    private void requestAndStart() {
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {

            requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    REQUEST_RECORD_AUDIO
            );
            return;
        }

        requestOverlayPermissionAndStart();
    }

    private void requestOverlayPermissionAndStart() {
        if (Build.VERSION.SDK_INT >= 23
                && !Settings.canDrawOverlays(this)) {

            waitingForOverlayPermission = true;

            status.setText("状态：需要允许 LiveSub AI 显示悬浮窗");

            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())
                );

                startActivity(intent);

            } catch (Exception error) {
                waitingForOverlayPermission = false;
                status.setText("状态：无法打开悬浮窗权限设置");
            }

            return;
        }

        startAudioService();
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (!waitingForOverlayPermission) {
            return;
        }

        waitingForOverlayPermission = false;

        if (Build.VERSION.SDK_INT < 23
                || Settings.canDrawOverlays(this)) {

            requestAndStart();

        } else {
            status.setText("状态：未获得悬浮窗权限，字幕无法覆盖其他应用");
        }
    }

    private void startAudioService() {
        Intent intent = new Intent(
                this,
                LiveSubAudioService.class
        );
        intent.setAction(LiveSubAudioService.ACTION_START);

        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }

        status.setText("状态：已请求启动");
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults) {

        super.onRequestPermissionsResult(
                requestCode,
                permissions,
                grantResults
        );

        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.length > 0
                    && grantResults[0]
                    == PackageManager.PERMISSION_GRANTED) {

                requestOverlayPermissionAndStart();

            } else {
                status.setText("状态：未获得录音权限");
            }
        }
    }

    private int dp(int value) {
        return (int) (
                value * getResources()
                        .getDisplayMetrics().density + 0.5f
        );
    }
}
