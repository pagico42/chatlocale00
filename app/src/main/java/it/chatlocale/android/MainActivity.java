package it.chatlocale.android;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int REQ_PICK_FILE = 1001;
    private static final String PREFS_NAME = "ChatLocalePrefs";

    EditText name, code, port, ip, message;
    TextView log, status, myIpView;
    ProgressBar progressBar;
    ScrollView logScroll;
    Spinner targetSpinner;
    ArrayAdapter<String> targetAdapter;
    final List<String> targetList = new ArrayList<String>();

    LinearLayout root;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running = false;
    ServerSocket server;
    final List<Peer> peers = Collections.synchronizedList(new ArrayList<Peer>());
    final Set<String> seenIds = Collections.synchronizedSet(new HashSet<String>());
    ExecutorService pool = Executors.newCachedThreadPool();
    String myName = "Android", sharedCode = "1234";
    int portNum = 5050;

    static class Peer {
        Socket s; DataInputStream in; DataOutputStream out; String peerName, peerIp;
        Peer(Socket s, String n, String ip) throws Exception {
            this.s = s; peerName = n; peerIp = ip;
            in = new DataInputStream(s.getInputStream());
            out = new DataOutputStream(s.getOutputStream());
        }
    }

    // Registro limitato: evita che il TextView diventi sempre piu' pesante.
    private static final int MAX_LOG_LINES = 350;

    void add(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                boolean wasAtBottom = false;
                if (logScroll != null && logScroll.getChildCount() > 0) {
                    View child = logScroll.getChildAt(0);
                    int bottom = child.getBottom();
                    int viewport = logScroll.getScrollY() + logScroll.getHeight();
                    wasAtBottom = bottom - viewport <= 32;
                }

                String updated = log.getText().toString() + s + "\n";
                int lines = 0;
                for (int i = updated.length() - 1; i >= 0; i--) {
                    if (updated.charAt(i) == '\n' && ++lines > MAX_LOG_LINES) {
                        updated = updated.substring(i + 1);
                        break;
                    }
                }
                log.setText(updated);

                // Segui i nuovi messaggi solo se la vista era gia' in fondo.
                if (wasAtBottom && logScroll != null) {
                    logScroll.post(new Runnable() {
                        @Override
                        public void run() {
                            logScroll.fullScroll(View.FOCUS_DOWN);
                        }
                    });
                }
            }
        });
    }

    void status(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                status.setText("Stato: " + s);
            }
        });
    }

    void updateProgress(final int percent, final boolean visible) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (progressBar != null) {
                    progressBar.setVisibility(visible ? View.VISIBLE : View.GONE);
                    progressBar.setProgress(Math.max(0, Math.min(100, percent)));
                }
            }
        });
    }

    void refreshMyIp() {
        Set<String> ips = localIPs();
        final String display;
        if (ips.isEmpty()) {
            display = "Mio IP: non connesso al Wi-Fi";
        } else {
            StringBuilder sb = new StringBuilder("Mio IP: ");
            boolean first = true;
            for (String addr : ips) {
                if (!first) sb.append(" / ");
                sb.append(addr);
                first = false;
            }
            display = sb.toString();
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (myIpView != null) {
                    myIpView.setText(display);
                }
            }
        });
    }

    void saveSettings() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            SharedPreferences.Editor ed = prefs.edit();
            ed.putString("name", name.getText().toString().trim());
            ed.putString("code", code.getText().toString());
            ed.putString("port", port.getText().toString().trim());
            ed.putString("ip", ip.getText().toString().trim());
            ed.commit();
        } catch (Exception e) {}
    }

    void loadSettings() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String savedName = prefs.getString("name", "");
            if (savedName.length() > 0) name.setText(savedName);
            code.setText(prefs.getString("code", "1234"));
            port.setText(prefs.getString("port", "5050"));
            ip.setText(prefs.getString("ip", ""));
        } catch (Exception e) {}
    }

    void addTarget(final String peerName, final String peerIp) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                String item = peerName + " (" + peerIp + ")";
                if (!targetList.contains(item)) {
                    targetList.add(item);
                    targetAdapter.notifyDataSetChanged();
                }
            }
        });
    }

    void removeTarget(final String peerIp) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                String suffix = "(" + peerIp + ")";
                int selected = targetSpinner.getSelectedItemPosition();
                for (int i = targetList.size() - 1; i >= 1; i--) {
                    if (targetList.get(i).endsWith(suffix)) {
                        targetList.remove(i);
                        if (selected == i) {
                            targetSpinner.setSelection(0);
                        }
                    }
                }
                targetAdapter.notifyDataSetChanged();
            }
        });
    }

    void resetTargets() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                targetList.clear();
                targetList.add("Tutti i PC");
                targetAdapter.notifyDataSetChanged();
                targetSpinner.setSelection(0);
            }
        });
    }

    void frame(DataOutputStream out, int type, byte[] data) throws Exception {
        out.writeByte(type);
        int len = data == null ? 0 : data.length;
        out.writeByte(len & 255);
        out.writeByte((len >> 8) & 255);
        out.writeByte((len >> 16) & 255);
        out.writeByte((len >> 24) & 255);
        if (len > 0) out.write(data);
        out.flush();
    }

    static class Packet {
        int type; byte[] data;
        Packet(int t, byte[] d) { type = t; data = d; }
    }

    Packet readPacket(DataInputStream in) throws Exception {
        int type = in.readUnsignedByte();
        int a = in.readUnsignedByte(), b = in.readUnsignedByte(), c = in.readUnsignedByte(), d = in.readUnsignedByte();
        int len = a | (b << 8) | (c << 16) | (d << 24);
        if (len < 0 || len > 70000) throw new IOException("Frame non valido");
        byte[] data = new byte[len];
        in.readFully(data);
        return new Packet(type, data);
    }

    void sendDirectoryEntry(Peer dest, String action, String pName, String pIp) {
        try {
            byte[] b = (action + "\n" + pName + "\n" + pIp).getBytes("UTF-8");
            synchronized (dest.out) { frame(dest.out, 11, b); }
        } catch (Exception e) {}
    }

    void addPeer(Socket s, String peerName, String peerIp) throws Exception {
        final Peer p = new Peer(s, peerName, peerIp);
        synchronized (peers) {
            for (Peer q : peers) {
                sendDirectoryEntry(p, "ADD", q.peerName, q.peerIp);
                sendDirectoryEntry(q, "ADD", p.peerName, p.peerIp);
            }
            peers.add(p);
        }
        addTarget(peerName, peerIp);
        add("Collegato: " + peerName + " (" + peerIp + ")");
        pool.submit(new Runnable() {
            @Override
            public void run() {
                reader(p);
            }
        });
    }

    Set<String> localIPs() {
        Set<String> result = new LinkedHashSet<String>();
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface ni = nets.nextElement();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) {
                        String hostAddr = a.getHostAddress();
                        if (!hostAddr.startsWith("169.254.")) {
                            result.add(hostAddr);
                        }
                    }
                }
            }
        } catch (Exception e) {}
        return result;
    }

    void relay(int type, byte[] rawData, Peer exclude) {
        synchronized (peers) {
            for (Peer q : new ArrayList<Peer>(peers)) {
                if (q != exclude) {
                    try { synchronized (q.out) { frame(q.out, type, rawData); } } catch (Exception e) {}
                }
            }
        }
    }

    void relayToList(List<Peer> dests, int type, byte[] rawData) {
        for (Peer q : dests) {
            try {
                synchronized (q.out) {
                    frame(q.out, type, rawData);
                }
            } catch (Exception e) {}
        }
    }

    void handlePrivate(Peer sender, byte[] rawData, String data) {
        String[] parts = data.split("\\n", 3);
        if (parts.length < 2) return;

        String target = parts[0];
        String from = (parts.length == 3) ? parts[1] : sender.peerName;
        String msg = (parts.length == 3) ? parts[2] : parts[1];

        if (localIPs().contains(target)) {
            add("[Privato da " + from + "]: " + msg);
            return;
        }

        Peer dest = null;
        synchronized (peers) {
            for (Peer q : peers) {
                if (q != sender && q.peerIp.equals(target)) {
                    dest = q;
                    break;
                }
            }
        }
        if (dest != null) {
            try {
                synchronized (dest.out) { frame(dest.out, 8, rawData); }
            } catch (Exception e) {}
        } else {
            relay(8, rawData, sender);
        }
    }

    private String safeFileName(String name) {
        if (name == null) name = "";
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.length() == 0) name = "file_ricevuto";
        if (name.length() > 150) name = name.substring(0, 150);
        return name;
    }

    private File getUniqueDownloadFile(String fileName) {
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, fileName);
        if (!f.exists()) return f;

        String stem = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            stem = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, UUID.randomUUID().toString().replace("-", "") + ext);
    }

    private void discardFile(FileOutputStream fos, File file) {
        if (fos != null) {
            try { fos.close(); } catch (Exception e) {}
        }
        if (file != null && file.exists()) {
            try { file.delete(); } catch (Exception e) {}
        }
    }

    void reader(Peer p) {
        FileOutputStream fos = null;
        File incomingFile = null;
        String incomingName = null;
        String fileOrigin = p.peerName;
        long expectedBytes = 0;
        long receivedBytes = 0;
        long lastProgressTime = 0;
        List<Peer> forwardPeers = null;

        try {
            while (running) {
                Packet packet = readPacket(p.in);
                int t = packet.type;

                if (t == 9) {
                    continue;
                } else if (t == 7) {
                    break;
                } else if (t == 2) {
                    String data = new String(packet.data, "UTF-8");
                    String[] x = data.split("\\n", 3);
                    if (x.length == 3 && seenIds.add(x[0])) {
                        add(x[1] + ": " + x[2]);
                        relay(2, packet.data, p);
                    }
                } else if (t == 8) {
                    String data = new String(packet.data, "UTF-8");
                    handlePrivate(p, packet.data, data);
                } else if (t == 10) {
                    String data = new String(packet.data, "UTF-8");
                    String[] x = data.split("\\n", 2);
                    if (x.length == 2 && seenIds.add(x[0])) {
                        add("[INFO] " + x[1]);
                        relay(10, packet.data, p);
                    }
                } else if (t == 11) {
                    String data = new String(packet.data, "UTF-8");
                    String[] dir = data.split("\\n", 3);
                    if (dir.length == 3) {
                        if ("ADD".equals(dir[0])) {
                            addTarget(dir[1], dir[2]);
                            add("PC remoto disponibile: " + dir[1] + " (" + dir[2] + ")");
                        } else if ("DEL".equals(dir[0])) {
                            removeTarget(dir[2]);
                            add("PC remoto disconnesso: " + dir[1] + " (" + dir[2] + ")");
                        }
                    }
                } else if (t == 3) {
                    discardFile(fos, incomingFile);
                    fos = null; incomingFile = null; forwardPeers = null;

                    String header = new String(packet.data, "UTF-8");
                    String[] parts = header.split("\\n", 5);
                    incomingName = safeFileName(parts[0]);
                    expectedBytes = 0;
                    if (parts.length > 1) {
                        try { expectedBytes = Long.parseLong(parts[1]); } catch (Exception e) {}
                    }
                    fileOrigin = (parts.length > 2 && parts[2].length() > 0) ? parts[2] : p.peerName;
                    String idFile = (parts.length > 3) ? parts[3] : "";
                    String targetFile = (parts.length > 4) ? parts[4] : "";
                    receivedBytes = 0;

                    if (idFile.length() > 0 && !seenIds.add(idFile)) {
                        // Trasferimento gia' gestito
                    } else {
                        boolean isForMe = (targetFile.length() == 0) || localIPs().contains(targetFile);
                        List<Peer> relays = new ArrayList<Peer>();
                        synchronized (peers) {
                            for (Peer q : peers) {
                                if (q == p) continue;
                                if (targetFile.length() == 0 || q.peerIp.equals(targetFile) || !isForMe) {
                                    relays.add(q);
                                }
                            }
                        }
                        if (relays.size() > 0) {
                            forwardPeers = relays;
                            relayToList(forwardPeers, 3, packet.data);
                        }
                        if (isForMe) {
                            try {
                                incomingFile = getUniqueDownloadFile(incomingName);
                                fos = new FileOutputStream(incomingFile);
                                updateProgress(0, true);
                                add("Ricezione file da " + fileOrigin + ": " + incomingName + " (" + expectedBytes + " byte)...");
                            } catch (Exception ex) {
                                fos = null;
                                updateProgress(0, false);
                                add("Errore creazione file locale: " + ex.getMessage());
                            }
                        }
                    }
                } else if (t == 4) {
                    if (forwardPeers != null) {
                        relayToList(forwardPeers, 4, packet.data);
                    }
                    if (fos != null) {
                        try {
                            fos.write(packet.data);
                            receivedBytes += packet.data.length;
                            long now = System.currentTimeMillis();
                            if (now - lastProgressTime > 250 && expectedBytes > 0) {
                                lastProgressTime = now;
                                int perc = (int) Math.min(100, (100 * receivedBytes) / expectedBytes);
                                updateProgress(perc, true);
                                status("Ricezione " + incomingName + ": " + perc + "%");
                            }
                        } catch (Exception ex) {
                            discardFile(fos, incomingFile);
                            fos = null; incomingFile = null;
                            updateProgress(0, false);
                        }
                    }
                } else if (t == 5) {
                    if (forwardPeers != null) {
                        relayToList(forwardPeers, 5, packet.data);
                        forwardPeers = null;
                    }
                    if (fos != null) {
                        try { fos.close(); } catch (Exception e) {}
                        fos = null;
                        updateProgress(100, false);
                        add("File RICEVUTO da " + fileOrigin + ": " + incomingName + " -> " + incomingFile.getAbsolutePath());
                        status("File ricevuto: " + incomingName);
                        incomingFile = null;
                    }
                } else if (t == 6) {
                    if (forwardPeers != null) {
                        relayToList(forwardPeers, 6, packet.data);
                        forwardPeers = null;
                    }
                    discardFile(fos, incomingFile);
                    fos = null; incomingFile = null;
                    updateProgress(0, false);
                    add("Trasferimento file annullato da " + fileOrigin);
                }
            }
        } catch (Exception e) {}

        if (forwardPeers != null) {
            relayToList(forwardPeers, 6, new byte[0]);
        }
        discardFile(fos, incomingFile);

        boolean removed = peers.remove(p);
        try { p.s.close(); } catch (Exception e) {}
        if (removed) {
            removeTarget(p.peerIp);
            add("Disconnesso: " + p.peerName);
            synchronized (peers) {
                for (Peer q : peers) sendDirectoryEntry(q, "DEL", p.peerName, p.peerIp);
            }
        }
    }

    void handshake(Socket s, boolean outbound) throws Exception {
        s.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(s.getInputStream());
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        frame(out, 1, (myName + "\n" + sharedCode).getBytes("UTF-8"));
        Packet packet = readPacket(in);
        if (packet.type != 1) { s.close(); throw new IOException("Handshake non valido"); }
        String[] parts = new String(packet.data, "UTF-8").split("\\n", 2);
        if (parts.length < 2 || !parts[1].equals(sharedCode)) { s.close(); throw new IOException("Codice errato"); }
        addPeer(s, parts[0], s.getInetAddress().getHostAddress());
    }

    void startServer() {
        saveSettings();
        refreshMyIp();
        if (running) {
            status("Server gia' attivo sulla porta " + portNum);
            return;
        }
        try {
            myName = name.getText().toString().trim();
            if (myName.length() == 0) myName = "Android";
            sharedCode = code.getText().toString();
            portNum = Integer.parseInt(port.getText().toString().trim());
            running = true;
            server = new ServerSocket(portNum);
            status("In ascolto sulla porta " + portNum);
            add("Server avviato sulla porta " + portNum + ".");
            pool.submit(new Runnable() {
                @Override
                public void run() {
                    while (running) {
                        try {
                            final Socket s = server.accept();
                            pool.submit(new Runnable() {
                                @Override
                                public void run() {
                                    try { handshake(s, false); } catch (Exception e) { add("Connessione rifiutata: " + e.getMessage()); }
                                }
                            });
                        } catch (Exception e) {
                            if (running) status("Server: " + e.getMessage());
                        }
                    }
                }
            });
        } catch (Exception e) {
            running = false;
            status("Errore: " + e.getMessage());
        }
    }

    void disconnectAll() {
        running = false;
        try {
            if (server != null) {
                server.close();
                server = null;
            }
        } catch (Exception e) {}

        List<Peer> toClose = new ArrayList<Peer>();
        synchronized (peers) {
            toClose.addAll(peers);
            peers.clear();
        }
        for (Peer p : toClose) {
            try {
                synchronized (p.out) { frame(p.out, 7, null); }
            } catch (Exception e) {}
            try { p.s.close(); } catch (Exception e) {}
        }
        resetTargets();
        updateProgress(0, false);
        status("Disconnesso");
        add("Tutte le connessioni sono state chiuse.");
    }

    void connect() {
        saveSettings();
        refreshMyIp();
        final String host = ip.getText().toString().trim();
        if (host.length() == 0) { add("Inserisci IP del PC."); return; }
        if (localIPs().contains(host)) {
            add("Non puoi collegarti al tuo stesso IP (" + host + ").");
            return;
        }
        if (!running) {
            startServer();
        }
        pool.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(host, portNum), 3000);
                    handshake(s, true);
                    status("Collegato a " + host);
                } catch (Exception e) {
                    add("Connessione fallita: " + e.getMessage());
                }
            }
        });
    }

    String getSelectedTargetIp() {
        Object sel = targetSpinner.getSelectedItem();
        if (sel == null) return "";
        String str = sel.toString();
        if ("Tutti i PC".equals(str)) return "";
        int open = str.lastIndexOf('(');
        int close = str.lastIndexOf(')');
        if (open != -1 && close > open) {
            return str.substring(open + 1, close);
        }
        return "";
    }

    void send() {
        String msg = message.getText().toString();
        if (msg.trim().length() == 0) return;

        String targetIp = getSelectedTargetIp();
        try {
            if (targetIp.length() == 0) {
                String id = UUID.randomUUID().toString().replace("-", "");
                seenIds.add(id);
                byte[] data = (id + "\n" + myName + "\n" + msg).getBytes("UTF-8");
                int ok = 0;
                synchronized (peers) {
                    for (Peer p : new ArrayList<Peer>(peers)) {
                        try { synchronized (p.out) { frame(p.out, 2, data); } ok++; } catch (Exception e) {}
                    }
                }
                add(myName + ": " + msg + " (inviato a " + ok + ")");
            } else {
                byte[] data = (targetIp + "\n" + myName + "\n" + msg).getBytes("UTF-8");
                boolean directFound = false;
                synchronized (peers) {
                    for (Peer p : peers) {
                        if (p.peerIp.equals(targetIp)) {
                            directFound = true;
                            break;
                        }
                    }
                    for (Peer p : new ArrayList<Peer>(peers)) {
                        if (!directFound || p.peerIp.equals(targetIp)) {
                            try { synchronized (p.out) { frame(p.out, 8, data); } } catch (Exception e) {}
                        }
                    }
                }
                add("Tu [Privato a " + targetSpinner.getSelectedItem() + "]: " + msg);
            }
            message.setText("");
        } catch (Exception e) {
            add("Errore invio: " + e.getMessage());
        }
    }

    void pickFileToSend() {
        if (peers.isEmpty()) {
            add("Nessun dispositivo connesso per inviare file.");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, "Seleziona file da inviare"), REQ_PICK_FILE);
        } catch (Exception e) {
            add("Nessun file manager disponibile sul dispositivo.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final String targetIp = getSelectedTargetIp();
            final String targetLabel = targetSpinner.getSelectedItem() != null
                    ? targetSpinner.getSelectedItem().toString() : "Tutti i PC";
            sendFileAsync(uri, targetIp, targetLabel);
        }
    }

    private void sendFileAsync(final Uri uri, final String targetIp, final String targetLabel) {
        pool.submit(new Runnable() {
            @Override
            public void run() {
                String fileName = "file_android";
                long fileSize = -1;

                Cursor cursor = null;
                try {
                    cursor = getContentResolver().query(uri, null, null, null, null);
                    if (cursor != null && cursor.moveToFirst()) {
                        int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (nameIdx != -1) fileName = cursor.getString(nameIdx);
                        int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                        if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) fileSize = cursor.getLong(sizeIdx);
                    }
                } catch (Exception e) {
                } finally {
                    if (cursor != null) cursor.close();
                }

                if ("file_android".equals(fileName) && uri.getLastPathSegment() != null) {
                    fileName = uri.getLastPathSegment();
                }

                if (fileSize < 0) {
                    InputStream tmp = null;
                    try {
                        tmp = getContentResolver().openInputStream(uri);
                        if (tmp != null) {
                            byte[] skipBuf = new byte[8192];
                            long count = 0;
                            int r;
                            while ((r = tmp.read(skipBuf)) != -1) count += r;
                            fileSize = count;
                        }
                    } catch (Exception e) {
                    } finally {
                        if (tmp != null) try { tmp.close(); } catch (Exception e) {}
                    }
                }

                List<Peer> destinations = new ArrayList<Peer>();
                synchronized (peers) {
                    for (Peer p : peers) {
                        if (targetIp.length() == 0 || p.peerIp.equals(targetIp)) {
                            destinations.add(p);
                        }
                    }
                    if (targetIp.length() > 0 && destinations.isEmpty()) {
                        destinations.addAll(peers);
                    }
                }

                if (destinations.isEmpty()) {
                    add("Nessun destinatario raggiungibile.");
                    return;
                }

                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) {
                        add("Impossibile aprire il file selezionato.");
                        return;
                    }

                    String idF = "";
                    if (targetIp.length() == 0) {
                        idF = UUID.randomUUID().toString().replace("-", "");
                        seenIds.add(idF);
                    }

                    String headerStr = fileName + "\n" + fileSize + "\n" + myName + "\n" + idF + "\n" + targetIp;
                    byte[] header = headerStr.getBytes("UTF-8");

                    List<Peer> activeDests = new ArrayList<Peer>();
                    for (Peer p : destinations) {
                        try {
                            synchronized (p.out) { frame(p.out, 3, header); }
                            activeDests.add(p);
                        } catch (Exception e) {}
                    }

                    updateProgress(0, true);
                    if (targetIp.length() > 0) {
                        add("Invio file privato a " + targetLabel + ": " + fileName + "...");
                    } else {
                        add("Invio file a tutti: " + fileName + "...");
                    }

                    byte[] buf = new byte[32768];
                    long sent = 0;
                    int n;
                    long lastUpdate = 0;

                    while ((n = in.read(buf)) > 0) {
                        sent += n;
                        byte[] chunk = (n == buf.length) ? buf : Arrays.copyOf(buf, n);
                        Iterator<Peer> it = activeDests.iterator();
                        while (it.hasNext()) {
                            Peer p = it.next();
                            try {
                                synchronized (p.out) { frame(p.out, 4, chunk); }
                            } catch (Exception e) {
                                it.remove();
                            }
                        }
                        long now = System.currentTimeMillis();
                        if (now - lastUpdate > 250 && fileSize > 0) {
                            lastUpdate = now;
                            int perc = (int) Math.min(100, (100 * sent) / fileSize);
                            updateProgress(perc, true);
                            status("Invio " + fileName + ": " + perc + "%");
                        }
                    }

                    for (Peer p : activeDests) {
                        try {
                            synchronized (p.out) { frame(p.out, 5, null); }
                        } catch (Exception e) {}
                    }

                    updateProgress(100, false);
                    add("File inviato con successo: " + fileName);
                    status("File inviato: " + fileName);
                } catch (Exception e) {
                    updateProgress(0, false);
                    add("Errore invio file: " + e.getMessage());
                } finally {
                    if (in != null) try { in.close(); } catch (Exception e) {}
                }
            }
        });
    }

    void makeButton(String txt, final Runnable r) {
        Button b = new Button(this);
        b.setText(txt);
        root.addView(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
    }

    EditText field(String hint, String val) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(val);
        root.addView(e);
        return e;
    }

    @Override
    public void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sc = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(10, 10, 10, 10);
        sc.addView(root);
        setContentView(sc);

        TextView title = new TextView(this);
        title.setText("Chat Locale Multi-PC");
        root.addView(title);

        myIpView = new TextView(this);
        myIpView.setTextColor(Color.parseColor("#0044AA"));
        myIpView.setPadding(0, 4, 0, 4);
        root.addView(myIpView);
        refreshMyIp();

        logScroll = new ScrollView(this);
        int chatHeight = (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 190, getResources().getDisplayMetrics());
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, chatHeight);
        logParams.setMargins(0, 6, 0, 6);
        logScroll.setLayoutParams(logParams);
        logScroll.setBackgroundColor(Color.parseColor("#F5F5F5"));
        logScroll.setPadding(8, 8, 8, 8);

        log = new TextView(this);
        log.setTextColor(Color.BLACK);
        log.setText("Chat inizializzata. Avvia ascolto o connetti un IP.\n");
        logScroll.addView(log);
        root.addView(logScroll);

        status = new TextView(this);
        status.setText("Stato: pronto");
        root.addView(status);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pbParams.setMargins(0, 4, 0, 6);
        progressBar.setLayoutParams(pbParams);
        root.addView(progressBar);

        TextView lblDest = new TextView(this);
        lblDest.setText("Destinatario (A):");
        root.addView(lblDest);

        targetList.add("Tutti i PC");
        targetAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, targetList);
        targetAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        targetSpinner = new Spinner(this);
        targetSpinner.setAdapter(targetAdapter);
        root.addView(targetSpinner);

        message = field("Messaggio", "");
        makeButton("Invia messaggio", new Runnable() {
            @Override
            public void run() { send(); }
        });
        makeButton("Invia file...", new Runnable() {
            @Override
            public void run() { pickFileToSend(); }
        });

        name = field("Nome dispositivo", android.os.Build.MODEL);
        code = field("Codice condiviso", "1234");
        port = field("Porta", "5050");
        ip = field("IP PC da collegare", "");

        loadSettings();

        makeButton("Avvia ascolto", new Runnable() {
            @Override
            public void run() { startServer(); }
        });
        makeButton("Connetti a IP", new Runnable() {
            @Override
            public void run() { connect(); }
        });
        makeButton("Disconnetti", new Runnable() {
            @Override
            public void run() { disconnectAll(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMyIp();
    }

    @Override
    protected void onPause() {
        saveSettings();
        super.onPause();
    }

    @Override
    public void onDestroy() {
        saveSettings();
        disconnectAll();
        pool.shutdownNow();
        super.onDestroy();
    }
}
