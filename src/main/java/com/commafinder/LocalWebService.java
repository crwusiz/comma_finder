package com.commafinder;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.SurfaceControlViewHost;
import android.view.WindowManager;

import androidx.annotation.RequiresApi;

import java.util.HashMap;
import java.util.Map;

/** Hosts the web UI in :web without launching an Activity or moving the user's task. */
@RequiresApi(30)
public final class LocalWebService extends Service {
    static final int ATTACH = 20, RESIZE = 21, READY = 22, UNAVAILABLE = 23;
    private final Map<String, Session> sessions = new HashMap<>();

    @Override
    public IBinder onBind(Intent intent) {
        // Each window has a distinct binding, including during Activity recreation.
        Session session = new Session();
        sessions.put(intent.getIdentifier(), session);
        return new Messenger(new Handler(Looper.getMainLooper(), session)).getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Session session = sessions.remove(intent.getIdentifier());
        if (session != null) session.release();
        return false;
    }

    @Override
    public void onDestroy() {
        for (Session session : sessions.values()) session.release();
        sessions.clear();
        super.onDestroy();
    }

    private final class Session implements Handler.Callback {
        private SurfaceControlViewHost host;
        private LocalWebPanel panel;
        private boolean released;

        @Override
        public boolean handleMessage(Message command) {
            if (released) return true;
            try {
                if (command.what == ATTACH) {
                    attach(command);
                } else if (command.what == RESIZE && host != null) {
                    host.relayout(command.arg1, command.arg2);
                } else if (panel != null) {
                    panel.handleCommand(command);
                }
            } catch (RemoteException gone) {
                release();
            } catch (RuntimeException failure) {
                Log.w("LocalWebService", "Cannot display web panel", failure);
                release();
                try {
                    command.replyTo.send(Message.obtain(null, UNAVAILABLE));
                } catch (RemoteException ignored) {
                    // The parent window has already closed.
                }
            }
            return true;
        }

        @SuppressWarnings("deprecation") // IBinder host tokens also work on Android 11–14.
        private void attach(Message command) throws RemoteException {
            Bundle args = command.getData();
            Display display = getSystemService(DisplayManager.class).getDisplay(args.getInt("display"));
            if (display == null || host != null) throw new IllegalStateException("Invalid display");
            Context window = createDisplayContext(display).createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION, null);
            Context context = new ContextThemeWrapper(window, R.style.AppTheme);
            host = new SurfaceControlViewHost(context, display, args.getBinder("token"));
            panel = new LocalWebPanel(context, args.getString("ip"), args.getString("url"), command.replyTo);
            host.setView(panel, command.arg1, command.arg2);
            SurfaceControlViewHost.SurfacePackage surface = host.getSurfacePackage();
            if (surface == null) throw new IllegalStateException("Missing web surface");
            try {
                command.replyTo.send(Message.obtain(null, READY, surface));
            } finally {
                surface.release();
            }
        }

        private void release() {
            if (released) return;
            released = true;
            if (panel != null) panel.destroy();
            if (host != null) host.release();
            panel = null;
            host = null;
        }
    }
}
