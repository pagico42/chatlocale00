package it.chatlocale.android;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    EditText name, code, port, ip, message;
    TextView log, status;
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

    void add(final String s) {
        ui.post(() -> {
            log.append(s + "\n");
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    void status(final String s) {
        ui.post(() -> status.setText("Stato: " + s));
    }

    void addTarget(final String peerName, final String peerIp) {
        ui.post(() -> {
            String item = peerName + " (" + peerIp + ")";
            if (!targetList.contains(item)) {
                targetList.add(item);
                targetAdapter.notifyDataSetChanged();
            }
        });
    }

    void removeTarget(final String peerIp) {
        ui.post(() -> {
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
        Peer p = new Peer(s, peerName, peerIp);
        synchronized (peers) {
            for (Peer q : peers) {
                sendDirectoryEntry(p, "ADD", q.peerName, q.peerIp);
                sendDirectoryEntry(q, "ADD", p.peerName, p.peerIp);
            }
            peers.add(p);
        }
        addTarget(peerName, peerIp);
        add("Collegato: " + peerName + " (" + peerIp + ")");
        pool.submit(() -> reader(p));
    }

    Set<String> localIPs() {
        Set<String> result = new HashSet<String>();
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface ni = nets.nextElement();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) {
                        result.add(a.getHostAddress());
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

    void handlePrivate(Peer sender, byte[] rawData, String data) {
        String[] parts = data.split("\\n", 3);
        if (parts.length < 2) {
            return;
        }
        String target = parts[0];
        String from = (parts.length == 3) ? parts[1] : sender.peerName;
        String msg = (parts.length == 3) ? parts[2] : parts[1];

        // Mostra il messaggio privato SOLO se l'IP destinatario appartiene a questo dispositivo Android
        if (localIPs().contains(target)) {
            add("[Privato da " + from + "]: " + msg);
            return;
        }

        // Altrimenti inoltra al destinatario senza mostrarlo in chat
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
                synchronized (dest.out) {
                    frame(dest.out, 8, rawData);
                }
            } catch (Exception e) {}
        } else {
            relay(8, rawData, sender);
        }
    }

    void reader(Peer p) {
        try {
            while (running) {
                Packet packet = readPacket(p.in);
                int t = packet.type;
                String data = new String(packet.data, "UTF-8");

                if (t == 9) {
                    continue; // T_PING
                } else if (t == 7) {
                    break; // T_BYE
                } else if (t == 2) {
                    String[] x = data.split("\\n", 3);
                    if (x.length == 3 && seenIds.add(x[0])) {
                        add(x[1] + ": " + x[2]);
                        relay(2, packet.data, p);
                    }
                } else if (t == 8) {
                    handlePrivate(p, packet.data, data);
                } else if (t == 10) {
                    String[] x = data.split("\\n", 2);
                    if (x.length == 2 && seenIds.add(x[0])) {
                        add("[INFO] " + x[1]);
                        relay(10, packet.data, p);
                    }
                } else if (t == 11) {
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
                }
            }
        } catch (Exception e) {}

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
        if (running) return;
        try {
            myName = name.getText().toString().trim();
            if (myName.length() == 0) myName = "Android";
            sharedCode = code.getText().toString();
            portNum = Integer.parseInt(port.getText().toString());
            running = true;
            server = new ServerSocket(portNum);
            status("In ascolto sulla porta " + portNum);
            pool.submit(() -> {
                while (running) {
                    try {
                        Socket s = server.accept();
                        pool.submit(() -> {
                            try { handshake(s, false); } catch (Exception e) { add("Connessione rifiutata: " + e.getMessage()); }
                        });
                    } catch (Exception e) {
                        if (running) status("Server: " + e.getMessage());
                    }
                }
            });
        } catch (Exception e) {
            running = false;
            status("Errore: " + e.getMessage());
        }
    }

    void connect() {
        final String host = ip.getText().toString().trim();
        if (host.length() == 0) { add("Inserisci IP del PC."); return; }
        pool.submit(() -> {
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, portNum), 3000);
                handshake(s, true);
                status("Collegato a " + host);
            } catch (Exception e) {
                add("Connessione fallita: " + e.getMessage());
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
                // Messaggio pubblico a tutti (T_TESTO = 2)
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
                // Messaggio privato (T_PRIV = 8)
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

    void makeButton(String txt, Runnable r) {
        Button b = new Button(this);
        b.setText(txt);
        root.addView(b);
        b.setOnClickListener(v -> r.run());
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

        // Area messaggi ricevuti in alto
        logScroll = new ScrollView(this);
        int chatHeight = (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 220, getResources().getDisplayMetrics());
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, chatHeight);
        logParams.setMargins(0, 8, 0, 8);
        logScroll.setLayoutParams(logParams);
        logScroll.setBackgroundColor(Color.parseColor("#F5F5F5"));
        logScroll.setPadding(8, 8, 8, 8);

        log = new TextView(this);
        log.setTextColor(Color.BLACK);
        log.setText("Chat inizializzata. Avvia ascolto su entrambi i dispositivi prima di connettere.\n");
        logScroll.addView(log);
        root.addView(logScroll);

        status = new TextView(this);
        status.setText("Stato: pronto");
        root.addView(status);

        // Selettore destinatario e invio messaggi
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
        makeButton("Invia messaggio", () -> send());

        // Impostazioni di rete
        name = field("Nome dispositivo", android.os.Build.MODEL);
        code = field("Codice condiviso", "1234");
        port = field("Porta", "5050");
        makeButton("Avvia ascolto", () -> startServer());

        ip = field("IP PC da collegare", "");
        makeButton("Connetti a IP", () -> connect());
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception e) {}
        synchronized (peers) {
            for (Peer p : peers) {
                try {
                    synchronized (p.out) { frame(p.out, 7, null); }
                    p.s.close();
                } catch (Exception e) {}
            }
        }
        pool.shutdownNow();
        super.onDestroy();
    }
}
