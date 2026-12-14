package com.commafinder;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.UUID;

/** Keeps the finder window in the foreground while showing a device's page. */
final class LocalWebScreen {
    private final AppCompatActivity activity;
    private final FrameLayout container;
    private final ExternalBrowserLauncher browser;
    private final Runnable close;
    private final Runnable disconnected;
    private final ActivityResultLauncher<Intent> filePicker;
    private final ActivityResultLauncher<String> permission;
    private Session active;
    private Session pickerOwner;
    private boolean pickerPending;
    private boolean resumed;
    private static boolean localProfileSet;

    private final OnBackPressedCallback back = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(container);
            if (active != null && active.ready) {
                boolean typing = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
                active.command(typing ? LocalWebPanel.HIDE_KEYBOARD : LocalWebPanel.BACK);
            } else {
                close.run();
            }
        }
    };

    LocalWebScreen(AppCompatActivity activity, FrameLayout container, ExternalBrowserLauncher browser,
                   Runnable close, Runnable disconnected) {
        this.activity = activity;
        this.container = container;
        this.browser = browser;
        this.close = close;
        this.disconnected = disconnected;
        activity.getOnBackPressedDispatcher().addCallback(activity, back);
        ViewCompat.setOnApplyWindowInsetsListener(container, (view, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        permission = activity.registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (active != null && resumed) active.command(LocalWebPanel.RESUME);
                });
        filePicker = activity.registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    pickerPending = false;
                    if (pickerOwner != null && pickerOwner == active) {
                        pickerOwner.fileResult(result.getResultCode(), result.getData());
                    }
                    pickerOwner = null;
                });
    }

    void show(String ip, Bundle state) {
        hide();
        String url = state == null ? null : state.getString("webUrl");
        if (state != null) pickerPending = state.getBoolean("webPickerPending");
        container.setVisibility(View.VISIBLE);
        ViewCompat.requestApplyInsets(container);
        back.setEnabled(true);
        active = new Session(ip, url);
        if (Build.VERSION.SDK_INT >= 30) active.startRemote();
        else active.startLocal();
    }

    void saveState(Bundle state) {
        if (active != null) state.putString("webUrl", active.url);
        state.putBoolean("webPickerPending", pickerPending);
    }

    void setResumed(boolean value) {
        resumed = value;
        if (active != null && active.ready) {
            active.command(value ? LocalWebPanel.RESUME : LocalWebPanel.PAUSE);
        }
    }

    void hide() {
        back.setEnabled(false);
        Session old = active;
        active = null;
        pickerOwner = null;
        if (old != null) old.release();
        container.removeAllViews();
        container.setVisibility(View.GONE);
    }

    private final class Session implements ServiceConnection, SurfaceHolder.Callback, Handler.Callback {
        private final Messenger owner = new Messenger(new Handler(Looper.getMainLooper(), this));
        private final String ip;
        private String url;
        private SurfaceView surface;
        private Messenger remote;
        private LocalWebPanel local;
        private boolean bindRequested;
        private boolean ready;
        private final Runnable attachTimeout = this::fallback;

        Session(String ip, String url) {
            this.ip = ip;
            this.url = url;
        }

        @RequiresApi(30)
        void startRemote() {
            TextView loading = new TextView(activity);
            loading.setText(R.string.local_web_loading);
            loading.setGravity(Gravity.CENTER);
            container.addView(loading);
            surface = new SurfaceView(activity);
            // Touches must reach the embedded controls before the host window.
            surface.setZOrderOnTop(true);
            surface.setFocusableInTouchMode(true);
            surface.getHolder().addCallback(this);
            container.addView(surface);
            container.postDelayed(attachTimeout, 10_000);
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {}

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {}

        @Override
        @RequiresApi(30)
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            if (this != active || surface == null || width <= 0 || height <= 0) return;
            if (remote != null) {
                send(Message.obtain(null, LocalWebService.RESIZE, width, height));
            } else if (!bindRequested) {
                Intent intent = new Intent(activity, LocalWebService.class)
                        .setIdentifier(UUID.randomUUID().toString());
                bindRequested = true;
                try {
                    // This process draws the active screen. Give it the same foreground
                    // priority as its host only while the finder is in the foreground.
                    if (activity.bindService(intent, this, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) {
                        return;
                    }
                } catch (SecurityException denied) {
                    Log.w("LocalWebScreen", "Cannot bind web service", denied);
                }
                fallback();
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        @RequiresApi(30)
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (active != this || !bindRequested) return;
            IBinder token = surface.getHostToken();
            if (token == null || surface.getDisplay() == null) {
                fallback();
                return;
            }
            remote = new Messenger(binder);
            Message message = Message.obtain(null, LocalWebService.ATTACH, surface.getWidth(), surface.getHeight());
            Bundle args = message.getData();
            args.putBinder("token", token);
            args.putInt("display", surface.getDisplay().getDisplayId());
            args.putString("ip", ip);
            args.putString("url", url);
            send(message);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            if (active == this && bindRequested) disconnected.run();
        }

        @Override
        public void onBindingDied(ComponentName name) {
            onServiceDisconnected(name);
        }

        @Override
        public void onNullBinding(ComponentName name) {
            fallback();
        }

        private void fallback() {
            if (active != this || local != null) return;
            release();
            container.removeAllViews();
            // Discard late messages (including a pending surface) from the old binding.
            active = new Session(ip, url);
            active.startLocal();
        }

        void startLocal() {
            // Android 10 has no SurfaceControlViewHost. Some displays also reject embedding.
            try {
                if (Build.VERSION.SDK_INT >= 30 && !localProfileSet) {
                    WebView.setDataDirectorySuffix("inline");
                    localProfileSet = true;
                }
                local = new LocalWebPanel(activity, ip, url, owner);
                container.addView(local);
                ready = true;
                if (resumed) command(LocalWebPanel.RESUME);
            } catch (RuntimeException unavailable) {
                Log.w("LocalWebScreen", "Cannot display local web panel", unavailable);
                disconnected.run();
            }
        }

        void command(int action) {
            send(Message.obtain(null, action));
        }

        private void fileResult(int code, Intent data) {
            send(Message.obtain(null, LocalWebPanel.FILE_RESULT, code, 0, data));
        }

        private void send(Message message) {
            if (active != this) return;
            if (local != null) {
                local.handleCommand(message);
                message.recycle();
            } else if (remote != null) {
                message.replyTo = owner;
                try {
                    remote.send(message);
                } catch (RemoteException gone) {
                    disconnected.run();
                }
            }
        }

        @Override
        public boolean handleMessage(Message event) {
            if (Build.VERSION.SDK_INT >= 30 && event.what == LocalWebService.READY) {
                attach((SurfaceControlViewHost.SurfacePackage) event.obj);
                return true;
            }
            if (active != this) return true;
            switch (event.what) {
                case LocalWebService.UNAVAILABLE -> fallback();
                case LocalWebPanel.PAGE -> url = event.obj.toString();
                case LocalWebPanel.CLOSE -> close.run();
                case LocalWebPanel.BROWSER -> browser.open(event.obj.toString());
                case LocalWebPanel.PERMISSION -> permission.launch(LocalNetworkPermission.PERMISSION);
                case LocalWebPanel.SETTINGS -> activity.startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + activity.getPackageName())));
                case LocalWebPanel.PICK_FILE -> chooseFile((Intent) event.obj);
            }
            return true;
        }

        @RequiresApi(30)
        private void attach(SurfaceControlViewHost.SurfacePackage page) {
            if (active != this || surface == null) {
                page.release();
                return;
            }
            container.removeCallbacks(attachTimeout);
            try {
                surface.setChildSurfacePackage(page);
            } catch (RuntimeException unavailable) {
                page.release();
                fallback();
                return;
            }
            container.removeViewAt(0);
            surface.requestFocus();
            ready = true;
            if (resumed) command(LocalWebPanel.RESUME);
        }

        private void chooseFile(Intent intent) {
            if (pickerPending) {
                fileResult(AppCompatActivity.RESULT_CANCELED, null);
                return;
            }
            pickerPending = true;
            pickerOwner = this;
            try {
                filePicker.launch(intent);
            } catch (RuntimeException noPicker) {
                pickerOwner = null;
                pickerPending = false;
                fileResult(AppCompatActivity.RESULT_CANCELED, null);
            }
        }

        void release() {
            container.removeCallbacks(attachTimeout);
            if (surface != null) surface.getHolder().removeCallback(this);
            // Android tracks the connection even when bindService returned false.
            if (bindRequested) {
                bindRequested = false;
                activity.unbindService(this);
            }
            if (local != null) local.destroy();
            surface = null;
            remote = null;
            ready = false;
            local = null;
        }
    }
}
