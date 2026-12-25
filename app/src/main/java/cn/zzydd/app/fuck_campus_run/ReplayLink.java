package cn.zzydd.app.fuck_campus_run;

import android.Manifest;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

//【回放通信】广播传递受签名权限保护的连接邀请，位置帧只通过 Binder 发给已订阅的进程。
final class ReplayLink {
    static final String SOURCE = BuildConfig.APPLICATION_ID;
    private static final String CONTROL = SOURCE + ".permission.REPLAY_CONTROL";
    private static final String REQUEST = SOURCE + ".REQUEST", OFFER = SOURCE + ".OFFER";
    private static final String DISCOVER = SOURCE + ".DISCOVER";
    private static final int SUBSCRIBE = 1, FRAME = 2, STOP = 3, DELIVERED = 4, SUSPEND = 5;
    static final int ANDROID = 1, AMAP = 2, BAIDU = 3, FRAMEWORK = 4, FAILURE = 5;

    private static Intent signal(String action, String pkg) {
        return new Intent(action).setPackage(pkg).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY);
    }

    private static boolean send(Messenger to, Messenger from, int type, int channel, Bundle data) {
        Message message = Message.obtain(null, type, channel, 0);
        message.replyTo = from;
        message.setData(data);
        try {
            to.send(message);
            return true;
        } catch (RemoteException e) {
            return false;
        }
    }

    static final class Publisher extends BroadcastReceiver {
        private static final long SYSTEM_START_TIMEOUT_MS = 3000;
        private final Context context;
        private final boolean apps, system;
        private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
        private final Runnable onStateChanged;
        private final Runnable startupTimeout = this::checkSystemStart;
        private final Messenger address = new Messenger(main);
        private final Map<IBinder, Peer> peers = new LinkedHashMap<>();
        private final int[] counts = new int[FRAMEWORK + 1];
        private Bundle latest;
        private boolean closed, failed;
        private String systemWarning;

        private final class Peer implements IBinder.DeathRecipient {
            final Messenger target;
            final int uid;
            final boolean framework;
            long lastDelivery;
            boolean receiving;

            Peer(Messenger target, int uid, boolean framework) {
                this.target = target;
                this.uid = uid;
                this.framework = framework;
            }

            @Override public void binderDied() {
                main.post(this::detach);
            }

            private void detach() {
                if (!peers.remove(target.getBinder(), this) || lastDelivery == 0 || confirmed(framework)) return;
                if (framework) setSystemWarning("系统层已断开，尚未重新确认位置发布");
                else onStateChanged.run();
            }

            void transmit() {
                if (!framework && context.checkPermission(Manifest.permission.ACCESS_FINE_LOCATION, -1, uid)
                        != PackageManager.PERMISSION_GRANTED) {
                    if (receiving) {
                        send(target, address, SUSPEND, 0, null);
                        receiving = false;
                        boolean acknowledged = lastDelivery > 0;
                        lastDelivery = 0;
                        if (acknowledged && !confirmed(false)) onStateChanged.run();
                    }
                    return;
                }
                receiving = true;
                if (!send(target, address, FRAME, 0, latest)) {
                    detach();
                }
            }
        }

        Publisher(Context context, boolean apps, boolean system, Runnable onStateChanged) {
            this.context = context;
            this.apps = apps;
            this.system = system;
            this.onStateChanged = onStateChanged;
            if (apps) context.registerReceiver(this, new IntentFilter(REQUEST), Context.RECEIVER_EXPORTED);
            if (system) offer("android", true);
            if (apps) discover();
        }

        private void offer(String pkg, boolean framework) {
            context.sendBroadcast(signal(OFFER, pkg).putExtra("address", address)
                    .putExtra("owner", Process.myUid()).putExtra("framework", framework));
        }

        // 仅唤醒已在作用域进程中动态注册的订阅端。发现消息不携带定位或 Binder。
        private void discover() {
            context.sendBroadcast(new Intent(DISCOVER).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY));
        }

        private boolean authorize(int uid, Bundle hello) {
            PendingIntent identity = hello.getParcelable("identity", PendingIntent.class);
            return identity != null && Process.isApplicationUid(uid) && identity.getCreatorUid() == uid
                    && identity.getCreatorPackage() != null && !SOURCE.equals(identity.getCreatorPackage());
        }

        @Override public void onReceive(Context c, Intent intent) {
            PendingIntent identity = intent.getParcelableExtra("identity", PendingIntent.class);
            if (identity == null || !Process.isApplicationUid(identity.getCreatorUid())) return;
            String pkg = identity.getCreatorPackage();
            if (pkg != null && !SOURCE.equals(pkg)) offer(pkg, false);
        }

        private boolean receive(Message msg) {
            if (closed || msg.replyTo == null) return true;
            IBinder token = msg.replyTo.getBinder();
            Peer peer = peers.get(token);
            if (msg.what == SUBSCRIBE) {
                boolean framework = msg.arg1 == FRAMEWORK;
                if (framework) {
                    if (!system || msg.sendingUid != Process.SYSTEM_UID) return true;
                } else if (!apps || !authorize(msg.sendingUid, msg.getData())) return true;
                if (peer != null) return true;
                peer = new Peer(msg.replyTo, msg.sendingUid, framework);
                try {
                    token.linkToDeath(peer, 0);
                } catch (RemoteException e) { return true; }
                peers.put(token, peer);
                if (framework) {
                    failed = false;
                    if (systemWarning != null) checkSystemStart();
                }
                if (latest != null) peer.transmit();
            } else if (msg.what == DELIVERED && peer != null && peer.receiving && msg.sendingUid == peer.uid) {
                int channel = msg.arg1;
                if (peer.framework && channel == FAILURE) {
                    failed = true;
                    peer.lastDelivery = 0;
                    main.removeCallbacks(startupTimeout);
                    setSystemWarning("系统层定位发布失败，请查看框架日志");
                } else if (peer.framework ? channel == FRAMEWORK : channel >= ANDROID && channel <= BAIDU) {
                    boolean first = peer.lastDelivery == 0 && !confirmed(peer.framework);
                    peer.lastDelivery = SystemClock.elapsedRealtime();
                    counts[channel]++;
                    if (peer.framework && (first || systemWarning != null)) {
                        failed = false;
                        main.removeCallbacks(startupTimeout);
                        systemWarning = null;
                        onStateChanged.run();
                    } else if (first) onStateChanged.run();
                }
            }
            return true;
        }

        private boolean confirmed(boolean framework) {
            for (Peer peer : peers.values()) {
                if (peer.framework == framework && peer.receiving && peer.lastDelivery > 0) return true;
            }
            return false;
        }

        boolean waitingForApp() { return apps && !confirmed(false); }
        boolean waitingForSystem() { return system && (failed || !confirmed(true)); }

        boolean startConfirmed() {
            if (closed) return false;
            return system ? !waitingForSystem() : !waitingForApp();
        }

        private void checkSystemStart() {
            if (closed || failed || !waitingForSystem()) return;
            for (Peer peer : peers.values()) {
                if (peer.framework) {
                    setSystemWarning("系统层已连接，尚未收到位置发布确认");
                    return;
                }
            }
            setSystemWarning("系统层未连接，请检查框架设置中的「系统框架」作用域");
        }

        private void setSystemWarning(String text) {
            if (Objects.equals(text, systemWarning)) return;
            systemWarning = text;
            onStateChanged.run();
        }

        String systemWarning() { return systemWarning; }

        private boolean recent(boolean framework) {
            long now = SystemClock.elapsedRealtime();
            for (Peer p : peers.values()) {
                if (p.framework == framework && p.lastDelivery > 0 && now - p.lastDelivery < 3000) return true;
            }
            return false;
        }

        String status() {
            if (!apps && !system) return "仅预览";
            String app = recent(false) ? "回调中" : "未回调";
            String service = failed ? "系统失败" : recent(true) ? "系统已发" : "系统未发";
            return apps && system ? app + "·" + service : apps ? app : service;
        }

        void publish(ReplayFrame frame) {
            if (!apps && !system) return;
            if (system && latest == null) main.postDelayed(startupTimeout, SYSTEM_START_TIMEOUT_MS);
            latest = frame.encode();
            for (Peer p : new ArrayList<>(peers.values())) p.transmit();
        }

        void dump(PrintWriter out) {
            out.println("appStart=" + (!apps ? "off" : waitingForApp() ? "pending" : "confirmed")
                    + " systemStart=" + (!system ? "off" : failed ? "failed" : waitingForSystem() ? "pending" : "confirmed"));
            out.println("appLayer=" + apps + " systemLayer=" + system + " peers=" + peers.size()
                    + " android=" + counts[ANDROID] + " amap=" + counts[AMAP] + " baidu=" + counts[BAIDU]
                    + " frameworkPublished=" + counts[FRAMEWORK] + " frameworkFailed=" + failed);
            for (Peer p : peers.values()) out.println("  uid=" + p.uid + " framework=" + p.framework
                    + " lastDeliveryMs=" + p.lastDelivery);
        }

        void close() {
            closed = true;
            main.removeCallbacks(startupTimeout);
            systemWarning = null;
            if (apps) context.unregisterReceiver(this);
            for (Peer p : peers.values()) {
                send(p.target, address, STOP, 0, null);
                p.target.getBinder().unlinkToDeath(p, 0);
            }
            peers.clear();
            latest = null;
        }
    }

    static final class Subscriber extends BroadcastReceiver {
        private final Context context;
        private final boolean framework;
        private final PendingIntent identity;
        private final Consumer<Bundle> accept;
        private final Handler handler;
        private final Messenger address;
        private volatile Messenger server;
        private int ownerUid;
        private IBinder.DeathRecipient death;

        Subscriber(Context context, boolean framework, Consumer<Bundle> accept, Looper looper) {
            this.context = context;
            this.framework = framework;
            this.accept = accept;
            handler = new Handler(looper, this::receive);
            address = new Messenger(handler);
            IntentFilter filter = new IntentFilter(OFFER);
            if (!framework) filter.addAction(DISCOVER);
            identity = framework ? null : PendingIntent.getBroadcast(context, 0,
                    signal(SOURCE + ".IDENTITY", context.getPackageName()), PendingIntent.FLAG_IMMUTABLE);
            context.registerReceiver(this, filter, CONTROL, handler, Context.RECEIVER_EXPORTED);
            if (!framework) request();
        }

        private void request() {
            context.sendBroadcast(signal(REQUEST, SOURCE).putExtra("identity", identity));
        }

        @Override public void onReceive(Context c, Intent intent) {
            if (DISCOVER.equals(intent.getAction())) {
                request();
                return;
            }
            if (framework != intent.getBooleanExtra("framework", false)) return;
            Messenger offered = intent.getParcelableExtra("address", Messenger.class);
            int uid = intent.getIntExtra("owner", -1);
            if (offered == null || uid < 0 || offered.equals(server)) return;
            if (framework && !SOURCE.equals(context.getPackageManager().getNameForUid(uid))) return;
            if (server != null) disconnect(server);
            death = () -> handler.post(() -> disconnect(offered));
            try {
                offered.getBinder().linkToDeath(death, 0);
            } catch (RemoteException e) { return; }
            ownerUid = uid;
            server = offered;
            Bundle hello = new Bundle();
            if (!framework) hello.putParcelable("identity", identity);
            if (!send(offered, address, SUBSCRIBE, framework ? FRAMEWORK : ANDROID, hello)) disconnect(offered);
        }

        private boolean receive(Message msg) {
            if (msg.sendingUid != ownerUid || msg.replyTo == null || !msg.replyTo.equals(server)) return true;
            if (msg.what == STOP) disconnect(msg.replyTo);
            else if (msg.what == SUSPEND) accept.accept(null);
            else if (msg.what == FRAME) accept.accept(msg.getData());
            return true;
        }

        private void disconnect(Messenger sender) {
            if (!sender.equals(server)) return;
            server = null;
            sender.getBinder().unlinkToDeath(death, 0);
            accept.accept(null);
        }

        void delivered(int channel) {
            Messenger recipient = server;
            if (recipient != null) send(recipient, address, DELIVERED, channel, null);
        }
    }
}
