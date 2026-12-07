package local.lumix.g9injector;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Vibrator;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int VID = 0x04da;
    private static final int PID = 0x2370;
    private static final int STUB_BASE = 0x06a70000;
    private static final int PAYLOAD_BASE = 0x06a71000;
    private static final int SCRIPT_BASE = 0x06a7ffe0;
    private static final int AVIO_ADDR = 0x06418bb0;
    private static final int TIMEOUT_MS = 2000;
    private static final String ACTION_USB_PERM = "local.lumix.g9injector.USB_PERMISSION";

    private UsbManager usbManager;
    private TextView bannerText;
    private TextView usbStatusText;
    private ProgressBar progressBar;
    private CheckBox autoInjectChk;
    private Button btnInject;
    private Button btnStatus;
    private TextView logView;
    private ScrollView logScroll;

    private volatile boolean busy = false;
    private boolean pendingAutoInject = false;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERM.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted && dev != null) {
                    log("USB permission granted for DC-G9.");
                    if (pendingAutoInject || autoInjectChk.isChecked()) {
                        pendingAutoInject = false;
                        runInject(dev);
                    }
                } else {
                    setBanner("USB permission denied.", 0xFFEF4444);
                    log("USB permission denied.");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (isG9(dev)) {
                    log("DC-G9 plugged in!");
                    handleDeviceAttached(dev);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (isG9(dev)) {
                    usbStatusText.setText("DC-G9 disconnected — waiting for USB-OTG...");
                    usbStatusText.setTextColor(0xFF94A3B8);
                    log("DC-G9 unplugged.");
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        buildUi();

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERM);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
        receiverRegistered = true;

        checkIntentOrScan(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        checkIntentOrScan(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (receiverRegistered) {
            unregisterReceiver(usbReceiver);
            receiverRegistered = false;
        }
    }

    private void buildUi() {
        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (18 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B0F17);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Lumix G9 RAM Auto-Injector");
        title.setTextColor(Color.WHITE);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("100% volatile RAM-only (DC-G9 v2.7). Powering camera OFF restores stock firmware.\nHold Playback + AF/AE LOCK + Power ON, then plug USB-OTG.");
        sub.setTextColor(0xFF94A3B8);
        sub.setTextSize(12.5f);
        sub.setPadding(0, (int) (6 * dp), 0, (int) (14 * dp));
        root.addView(sub);

        usbStatusText = new TextView(this);
        usbStatusText.setText("Waiting for DC-G9 (04DA:2370) over USB-OTG...");
        usbStatusText.setTextColor(0xFF94A3B8);
        usbStatusText.setTextSize(14);
        usbStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        usbStatusText.setPadding(0, 0, 0, (int) (10 * dp));
        root.addView(usbStatusText);

        autoInjectChk = new CheckBox(this);
        autoInjectChk.setText("Auto-inject immediately when DC-G9 is plugged in");
        autoInjectChk.setTextColor(Color.WHITE);
        autoInjectChk.setChecked(true);
        root.addView(autoInjectChk);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, (int) (10 * dp), 0, (int) (10 * dp));

        btnInject = new Button(this);
        btnInject.setText("Unlock G9 Now (~12s)");
        btnInject.setBackgroundColor(0xFFC82333);
        btnInject.setTextColor(Color.WHITE);
        btnInject.setOnClickListener(v -> {
            UsbDevice dev = findG9();
            if (dev == null) {
                setBanner("No DC-G9 found. Boot in Service Mode & plug USB-OTG.", 0xFFF59E0B);
                return;
            }
            if (!usbManager.hasPermission(dev)) {
                pendingAutoInject = true;
                requestUsbPerm(dev);
            } else {
                runInject(dev);
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = (int) (8 * dp);
        btnRow.addView(btnInject, lp1);

        btnStatus = new Button(this);
        btnStatus.setText("Check Status");
        btnStatus.setBackgroundColor(0xFF1E293B);
        btnStatus.setTextColor(Color.WHITE);
        btnStatus.setOnClickListener(v -> {
            UsbDevice dev = findG9();
            if (dev == null) {
                setBanner("No DC-G9 found on USB-OTG.", 0xFFF59E0B);
                return;
            }
            if (!usbManager.hasPermission(dev)) {
                requestUsbPerm(dev);
            } else {
                runCheckStatus(dev);
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f);
        btnRow.addView(btnStatus, lp2);
        root.addView(btnRow);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar);

        bannerText = new TextView(this);
        bannerText.setText("Plug your G9 in Service Mode via USB-OTG to auto-inject.");
        bannerText.setTextColor(0xFF93C5FD);
        bannerText.setTextSize(14);
        bannerText.setTypeface(Typeface.DEFAULT_BOLD);
        bannerText.setPadding((int) (12 * dp), (int) (12 * dp), (int) (12 * dp), (int) (12 * dp));
        bannerText.setBackgroundColor(0xFF131A26);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = (int) (8 * dp);
        bp.bottomMargin = (int) (12 * dp);
        root.addView(bannerText, bp);

        logScroll = new ScrollView(this);
        logScroll.setBackgroundColor(0xFF080C12);
        logView = new TextView(this);
        logView.setTextColor(0xFF93C5FD);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(11.5f);
        logView.setPadding((int) (10 * dp), (int) (10 * dp), (int) (10 * dp), (int) (10 * dp));
        logView.setText("Ready.");
        logScroll.addView(logView);
        root.addView(logScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void checkIntentOrScan(Intent intent) {
        UsbDevice dev = null;
        if (intent != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
        }
        if (dev == null) dev = findG9();
        if (isG9(dev)) {
            handleDeviceAttached(dev);
        }
    }

    private void handleDeviceAttached(UsbDevice dev) {
        usbStatusText.setText("DC-G9 Connected (04DA:2370)");
        usbStatusText.setTextColor(0xFF4ADE80);
        if (!usbManager.hasPermission(dev)) {
            pendingAutoInject = autoInjectChk.isChecked();
            requestUsbPerm(dev);
        } else if (autoInjectChk.isChecked()) {
            runInject(dev);
        }
    }

    private void requestUsbPerm(UsbDevice dev) {
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, new Intent(ACTION_USB_PERM), flags);
        usbManager.requestPermission(dev, pi);
    }

    private boolean isG9(UsbDevice d) {
        return d != null && d.getVendorId() == VID && d.getProductId() == PID;
    }

    private UsbDevice findG9() {
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            if (isG9(d)) return d;
        }
        return null;
    }

    private void setBanner(final String msg, final int color) {
        runOnUiThread(() -> {
            bannerText.setText(msg);
            bannerText.setTextColor(color);
        });
    }

    private void log(final String msg) {
        final String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        runOnUiThread(() -> {
            logView.append("\n[" + ts + "] " + msg);
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setBusy(final boolean b) {
        busy = b;
        runOnUiThread(() -> {
            btnInject.setEnabled(!b);
            btnStatus.setEnabled(!b);
            progressBar.setVisibility(b ? View.VISIBLE : View.GONE);
        });
    }

    private void buzzSuccess() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                v.vibrate(new long[]{0, 90, 80, 140}, -1);
            }
        } catch (Throwable ignored) {}
    }

    private byte[] loadAssetBytes(String name) throws Exception {
        InputStream is = getAssets().open(name);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toByteArray();
    }

    private static final class G9Usb implements AutoCloseable {
        final UsbDeviceConnection conn;
        final UsbInterface iface;
        final UsbEndpoint epOut;
        final UsbEndpoint epIn;

        G9Usb(UsbManager mgr, UsbDevice dev) throws Exception {
            UsbInterface found = null;
            UsbEndpoint out = null, in = null;
            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface u = dev.getInterface(i);
                if (u.getInterfaceClass() == 0xff && u.getInterfaceSubclass() == 0xa0 && u.getInterfaceProtocol() == 0xb0) {
                    found = u;
                    for (int e = 0; e < u.getEndpointCount(); e++) {
                        UsbEndpoint ep = u.getEndpoint(e);
                        if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                            if (ep.getAddress() == 0x01) out = ep;
                            else if (ep.getAddress() == 0x82) in = ep;
                        }
                    }
                    break;
                }
            }
            if (found == null || out == null || in == null)
                throw new Exception("DC-G9 Service USB interface not found.");
            UsbDeviceConnection c = mgr.openDevice(dev);
            if (c == null) throw new Exception("Failed to open USB device.");
            if (!c.claimInterface(found, true)) {
                c.close();
                throw new Exception("Failed to claim USB interface 0.");
            }
            this.conn = c;
            this.iface = found;
            this.epOut = out;
            this.epIn = in;
        }

        private static byte checksum(byte[] f) {
            int s = 0;
            for (int i = 1; i < f.length - 2; i++) s = (s + (f[i] & 0xff)) & 0xff;
            return (byte) s;
        }

        private void prepare(int dir) throws Exception {
            int st = conn.controlTransfer(0x40, 0, 0, dir, null, 0, TIMEOUT_MS);
            if (st < 0) throw new Exception("USB setup dir=" + dir + " failed (" + st + ")");
        }

        int cmd48(boolean isWrite, boolean isU32, int addr, int writeVal) throws Exception {
            byte[] req = new byte[16];
            req[0] = 0x08; req[1] = 0x00; req[2] = (byte) 0xff; req[3] = 0x48;
            req[4] = (byte) (isWrite ? 1 : 0);
            req[5] = (byte) (isU32 ? 1 : 0);
            req[6] = (byte) (addr & 0xff);
            req[7] = (byte) ((addr >>> 8) & 0xff);
            req[8] = (byte) ((addr >>> 16) & 0xff);
            req[9] = (byte) ((addr >>> 24) & 0xff);
            if (isWrite) {
                req[10] = (byte) (writeVal & 0xff);
                req[11] = (byte) ((writeVal >>> 8) & 0xff);
                if (isU32) {
                    req[12] = (byte) ((writeVal >>> 16) & 0xff);
                    req[13] = (byte) ((writeVal >>> 24) & 0xff);
                }
            }
            req[14] = checksum(req);
            req[15] = 0x00;

            prepare(0);
            int n = conn.bulkTransfer(epOut, req, 16, TIMEOUT_MS);
            if (n != 16) throw new Exception("Bulk OUT failed (" + n + ")");

            Thread.sleep(2);

            byte[] rcls = new byte[1];
            prepare(1);
            n = conn.bulkTransfer(epIn, rcls, 1, TIMEOUT_MS);
            if (n != 1 || rcls[0] != 0x08) throw new Exception("Bad response class");

            byte[] rep = new byte[16];
            prepare(1);
            n = conn.bulkTransfer(epIn, rep, 16, TIMEOUT_MS);
            if (n != 16 || rep[0] != 0x08 || (rep[2] & 0xff) != 0xff || rep[3] != 0x49 ||
                rep[14] != checksum(rep) || rep[15] != 0) {
                throw new Exception("Bad 0x49 reply framing/checksum");
            }
            if (rep[4] != (isU32 ? 1 : 0)) throw new Exception("Reply width mismatch");

            int v = (rep[5] & 0xff) | ((rep[6] & 0xff) << 8);
            if (isU32) v |= ((rep[7] & 0xff) << 16) | ((rep[8] & 0xff) << 24);
            return v;
        }

        @Override
        public void close() {
            conn.releaseInterface(iface);
            conn.close();
        }
    }

    private static byte[] buildDefaultScriptBlob() {
        String script =
                "vlog on\n" +
                "nolimit on\n" +
                "hevc_vlog on\n" +
                "lut_all on\n" +
                "alli_4k30 on\n" +
                "alli_4k24 on\n" +
                "alli_fhd60 on\n" +
                "alli_fhd30 on\n" +
                "alli_fhd24 on\n" +
                "hide_in_menu on\n" +
                "guide off\n" +
                "magicmenu on\n" +
                "automations off\n";
        byte[] sb = script.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int len = (32 + sb.length + 1 + 3) & ~3;
        byte[] blob = new byte[len];
        // "RAMS" (0x52414d53) little-endian
        blob[0] = 0x53; blob[1] = 0x4d; blob[2] = 0x41; blob[3] = 0x52;
        blob[4] = (byte) (sb.length & 0xff);
        blob[5] = (byte) ((sb.length >>> 8) & 0xff);
        blob[6] = (byte) ((sb.length >>> 16) & 0xff);
        blob[7] = (byte) ((sb.length >>> 24) & 0xff);
        System.arraycopy(sb, 0, blob, 32, sb.length);
        return blob;
    }

    private void runInject(final UsbDevice dev) {
        if (busy) return;
        setBusy(true);
        setBanner("Uploading Auto-Run payload to DC-G9 RAM (~12s)...", 0xFF60A5FA);
        new Thread(() -> {
            try (G9Usb usb = new G9Usb(usbManager, dev)) {
                byte[] stub = loadAssetBytes("g9_ram_exec_stub.bin");
                byte[] payloadRaw = loadAssetBytes("PAYLOAD.BIN");
                if (payloadRaw.length <= 16) throw new Exception("Invalid PAYLOAD.BIN");
                byte[] payloadBody = new byte[payloadRaw.length - 16];
                System.arraycopy(payloadRaw, 16, payloadBody, 0, payloadBody.length);
                byte[] scriptBlob = buildDefaultScriptBlob();

                int[] bases = new int[]{ STUB_BASE, PAYLOAD_BASE, SCRIPT_BASE };
                byte[][] blobs = new byte[][]{ stub, payloadBody, scriptBlob };
                String[] names = new String[]{ "Auto-Run stub", "PAYLOAD.BIN", "SCRIPT.TXT" };

                int totalWords = 0;
                for (byte[] b : blobs) totalWords += (b.length + 3) / 4;
                int doneWords = 0;
                log("Zero-SD Auto-Run upload: " + (totalWords * 4) + " bytes (" + totalWords + " words)...");

                for (int c = 0; c < blobs.length; c++) {
                    byte[] raw = blobs[c];
                    int paddedLen = (raw.length + 3) & ~3;
                    byte[] padded = new byte[paddedLen];
                    System.arraycopy(raw, 0, padded, 0, raw.length);
                    int words = paddedLen / 4;
                    for (int i = 0; i < words; i++) {
                        int addr = bases[c] + i * 4;
                        int nw = (padded[i * 4] & 0xff)
                               | ((padded[i * 4 + 1] & 0xff) << 8)
                               | ((padded[i * 4 + 2] & 0xff) << 16)
                               | ((padded[i * 4 + 3] & 0xff) << 24);
                        int after = usb.cmd48(true, true, addr, nw);
                        if (after != nw) throw new Exception(String.format(Locale.US, "Verify mismatch at 0x%08x", addr));
                        doneWords++;
                        if ((doneWords & 15) == 0 || doneWords == totalWords) {
                            final int pct = (doneWords * 98) / Math.max(1, totalWords);
                            runOnUiThread(() -> progressBar.setProgress(pct));
                        }
                    }
                    log("Verified " + names[c] + " (" + paddedLen + " B).");
                }

                int cur = usb.cmd48(false, true, AVIO_ADDR, 0);
                if (cur != 0x0004b570 && cur != 0xb646f257) {
                    throw new Exception(String.format(Locale.US,
                            "Unsafe AVIO_FB_PUBLISH word 0x%08x (expected 0x0004b570 or 0xb646f257).", cur));
                }
                int after = usb.cmd48(true, true, AVIO_ADDR, 0xb226f257);
                if (after != 0xb226f257) throw new Exception("AVIO_FB_PUBLISH atomic trigger failed");
                log("Triggered 1-shot Auto-Run at 0x06418bb0! Payload executes automatically.");

                runOnUiThread(() -> progressBar.setProgress(100));
                buzzSuccess();
                setBanner("DONE! Auto-Activated — unplug USB and press WB in Live View to open the Magic Menu!", 0xFF4ADE80);
            } catch (Exception e) {
                log("ERROR: " + e.getMessage());
                setBanner("Unlock failed: " + e.getMessage(), 0xFFF87171);
            } finally {
                setBusy(false);
            }
        }).start();
    }

    private void runCheckStatus(final UsbDevice dev) {
        if (busy) return;
        setBusy(true);
        new Thread(() -> {
            try (G9Usb usb = new G9Usb(usbManager, dev)) {
                int st = usb.cmd48(false, true, 0x06a70f00, 0);
                int cnt = usb.cmd48(false, true, 0x06a70f04, 0);
                int scr = usb.cmd48(false, true, 0x06a70f08, 0);
                int vlog = usb.cmd48(false, true, 0x06140000, 0);
                String msg = String.format(Locale.US,
                        "Loader=0x%08x | Cmds=%d ok, %d err | Script=%s | V-Log=%s",
                        st, (cnt >>> 16), (cnt & 0xffff),
                        scr == 0x53435250 ? "OK" : String.format("0x%08x", scr),
                        vlog == 1 ? "ACTIVE" : "OFF");
                log(msg);
                setBanner(msg, 0xFF93C5FD);
            } catch (Exception e) {
                log("Status error: " + e.getMessage());
                setBanner("Status failed: " + e.getMessage(), 0xFFF87171);
            } finally {
                setBusy(false);
            }
        }).start();
    }
}
