package com.yalda.vpn;

import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** A small JSON-RPC client for one Concord core session. */
public final class CoreClient implements FrameReceiver {
    private static final String TAG = "YaldaVpn";

    private static final class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile JSONObject result;
        volatile String error;
    }

    private final BlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile long session;
    private volatile boolean closed;
    private Thread reader;

    public void start(String home, int sdkInt) throws Exception {
        session = Mobile.openSession(this);
        if (session == 0) {
            throw new IOException("Concord core did not start");
        }
        reader = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "concord-frames");
        reader.setDaemon(true);
        reader.start();

        JSONObject protocol = new JSONObject();
        protocol.put("min", 1);
        protocol.put("max", 1);
        JSONObject client = new JSONObject();
        client.put("name", "yalda");
        client.put("version", "1.1.0");
        JSONObject hello = new JSONObject();
        hello.put("protocol", protocol);
        hello.put("client", client);
        call("core.hello", hello, 15000);

        JSONObject init = new JSONObject();
        init.put("home", home);
        init.put("sdkInt", sdkInt);
        call("core.init", init, 30000);
    }

    public JSONObject call(String method, JSONObject params, long timeoutMs) throws Exception {
        if (closed || session == 0) {
            throw new IOException("core session is closed");
        }
        int id = nextId.getAndIncrement();
        JSONObject request = new JSONObject();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        if (params != null) {
            request.put("params", params);
        }
        Pending waiter = new Pending();
        pending.put(id, waiter);
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
        if (!Mobile.sendFrame(session, bytes)) {
            pending.remove(id);
            throw new IOException("core refused the message");
        }
        if (!waiter.latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            pending.remove(id);
            throw new TimeoutException(method + " timed out");
        }
        if (waiter.error != null) {
            throw new IllegalStateException(waiter.error);
        }
        return waiter.result == null ? new JSONObject() : waiter.result;
    }

    @Override
    public boolean onFrame(byte[] frame) {
        if (closed) {
            return false;
        }
        incoming.offer(frame);
        return true;
    }

    @Override
    public void onClosed() {
        closed = true;
        failPending("core session closed");
    }

    public void close() {
        closed = true;
        long id = session;
        session = 0;
        if (id != 0) {
            try {
                Mobile.closeSession(id);
            } catch (Throwable ignored) {
            }
        }
        if (reader != null) {
            reader.interrupt();
        }
        failPending("core session closed");
    }

    private void readLoop() {
        while (!closed) {
            byte[] frame;
            try {
                frame = incoming.take();
            } catch (InterruptedException e) {
                return;
            }
            try {
                JSONObject message = new JSONObject(new String(frame, StandardCharsets.UTF_8));
                if (!message.has("id") || message.isNull("id")) {
                    continue;
                }
                int id = message.optInt("id", -1);
                Pending waiter = pending.remove(id);
                if (waiter == null) {
                    continue;
                }
                if (message.has("error")) {
                    JSONObject error = message.optJSONObject("error");
                    if (error != null) {
                        String text = error.optString("message", "error");
                        String code = error.optString("code", "");
                        String data = error.optString("data", "");
                        waiter.error = text + (code.isEmpty() ? "" : " (" + code + ")")
                                + (data.isEmpty() ? "" : ": " + data);
                    } else {
                        waiter.error = message.optString("error", "error");
                    }
                } else {
                    waiter.result = message.optJSONObject("result");
                }
                waiter.latch.countDown();
            } catch (Throwable t) {
                AppLog.w(TAG, "bad core frame", t);
            }
        }
    }

    private void failPending(String reason) {
        List<Pending> waiters = new ArrayList<>(pending.values());
        pending.clear();
        for (Pending waiter : waiters) {
            if (waiter.error == null && waiter.result == null) {
                waiter.error = reason;
            }
            waiter.latch.countDown();
        }
    }
}
