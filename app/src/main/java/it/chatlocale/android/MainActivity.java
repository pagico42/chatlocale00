package it.chatlocale.android;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    EditText name, code, port, ip, message;
    TextView log, status;
    LinearLayout root;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running=false;
    ServerSocket server;
    final List<Peer> peers = Collections.synchronizedList(new ArrayList<Peer>());
    ExecutorService pool=Executors.newCachedThreadPool();
    String myName="Android", sharedCode="1234";
    int portNum=5050;

    static class Peer {
        Socket s; DataInputStream in; DataOutputStream out; String peerName, peerIp;
        Peer(Socket s,String n,String ip)throws Exception {this.s=s;peerName=n;peerIp=ip;
          in=new DataInputStream(s.getInputStream());out=new DataOutputStream(s.getOutputStream());}
    }
    void add(String s){ui.post(()->log.append(s+"\n"));}
    void status(String s){ui.post(()->status.setText("Stato: "+s));}
    void frame(DataOutputStream out,int type,byte[] data)throws Exception{
        out.writeByte(type); int len=data==null?0:data.length;
        out.writeByte(len&255);out.writeByte((len>>8)&255);out.writeByte((len>>16)&255);out.writeByte((len>>24)&255);
        if(len>0)out.write(data);out.flush();
    }
    byte[] readFrame(DataInputStream in)throws Exception{
        int type=in.readUnsignedByte(); int a=in.readUnsignedByte(),b=in.readUnsignedByte(),c=in.readUnsignedByte(),d=in.readUnsignedByte();
        int len=a|(b<<8)|(c<<16)|(d<<24); if(len<0||len>70000)throw new IOException("Frame non valido");
        byte[] data=new byte[len];in.readFully(data);return data;
    }
    int readType(DataInputStream in)throws Exception{
        int type=in.readUnsignedByte(); int a=in.readUnsignedByte(),b=in.readUnsignedByte(),c=in.readUnsignedByte(),d=in.readUnsignedByte();
        int len=a|(b<<8)|(c<<16)|(d<<24); if(len<0||len>70000)throw new IOException("Frame non valido");
        byte[] data=new byte[len];in.readFully(data); lastData=data; return type;
    }
    byte[] lastData;
    String[] hello(DataInputStream in)throws Exception{
        int t=readType(in); if(t!=1)return null;String[] parts=new String(lastData,"UTF-8").split("\n",2);
        return new String[]{parts.length>0?parts[0]:"?",parts.length>1?parts[1]:""};
    }
    void addPeer(Socket s,String peerName,String peerIp)throws Exception{
        Peer p=new Peer(s,peerName,peerIp);peers.add(p);add("Collegato: "+peerName+" ("+peerIp+")");
        pool.submit(()->reader(p));
    }
    void reader(Peer p){
        try{
            while(running){
                int t=readType(p.in);String data=new String(lastData,"UTF-8");
                if(t==2){String[] x=data.split("\n",3);if(x.length==3)add(x[1]+": "+x[2]);}
                else if(t==10){String[] x=data.split("\n",2);if(x.length==2)add("[INFO] "+x[1]);}
            }
        }catch(Exception e){ }
        peers.remove(p);try{p.s.close();}catch(Exception e){} add("Disconnesso: "+p.peerName);
    }
    void handshake(Socket s,boolean outbound)throws Exception{
        s.setTcpNoDelay(true);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
        frame(out,1,(myName+"\n"+sharedCode).getBytes("UTF-8"));
        int t=readType(in); if(t!=1){s.close();throw new IOException("Handshake non valido");}
        String[] parts=new String(lastData,"UTF-8").split("\n",2);
        if(parts.length<2||!parts[1].equals(sharedCode)){s.close();throw new IOException("Codice errato");}
        addPeer(s,parts[0],s.getInetAddress().getHostAddress());
    }
    void startServer(){
        if(running)return;try{
            myName=name.getText().toString().trim();if(myName.length()==0)myName="Android";
            sharedCode=code.getText().toString();portNum=Integer.parseInt(port.getText().toString());
            running=true;server=new ServerSocket(portNum);
            status("In ascolto sulla porta "+portNum);
            pool.submit(()->{while(running){try{Socket s=server.accept();pool.submit(()->{try{handshake(s,false);}catch(Exception e){add("Connessione rifiutata: "+e.getMessage());}});}catch(Exception e){if(running)status("Server: "+e.getMessage());}}});
        }catch(Exception e){running=false;status("Errore: "+e.getMessage());}
    }
    void connect(){
        final String host=ip.getText().toString().trim();if(host.length()==0){add("Inserisci IP del PC.");return;}
        pool.submit(()->{try{Socket s=new Socket();s.connect(new InetSocketAddress(host,portNum),3000);handshake(s,true);status("Collegato a "+host);}catch(Exception e){add("Connessione fallita: "+e.getMessage());}});
    }
    void send(){
        String msg=message.getText().toString();if(msg.trim().length()==0)return;
        byte[] data=(UUID.randomUUID().toString().replace("-","")+"\n"+myName+"\n"+msg).getBytes();
        int ok=0;synchronized(peers){for(Peer p:new ArrayList<Peer>(peers)){try{synchronized(p.out){frame(p.out,2,data);}ok++;}catch(Exception e){}}}
        add(myName+": "+msg+" (inviato a "+ok+")");message.setText("");
    }
    void makeButton(String txt,Runnable r){Button b=new Button(this);b.setText(txt);root.addView(b);b.setOnClickListener(v->r.run());}
    EditText field(String hint,String val){EditText e=new EditText(this);e.setHint(hint);e.setText(val);root.addView(e);return e;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);ScrollView sc=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(1);root.setPadding(10,10,10,10);sc.addView(root);setContentView(sc);
        TextView title=new TextView(this);title.setText("Chat Locale Multi-PC");root.addView(title);
        name=field("Nome dispositivo",android.os.Build.MODEL);code=field("Codice condiviso","1234");port=field("Porta","5050");
        makeButton("Avvia ascolto",()->startServer());ip=field("IP PC da collegare","");
        makeButton("Connetti a IP",()->connect());message=field("Messaggio","");package it.chatlocale.android;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    EditText name, code, port, ip, message;
    TextView log, status;
    LinearLayout root;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running=false;
    ServerSocket server;
    final List<Peer> peers = Collections.synchronizedList(new ArrayList<Peer>());
    ExecutorService pool=Executors.newCachedThreadPool();
    String myName="Android", sharedCode="1234";
    int portNum=5050;

    static class Peer {
        Socket s; DataInputStream in; DataOutputStream out; String peerName, peerIp;
        Peer(Socket s,String n,String ip)throws Exception {this.s=s;peerName=n;peerIp=ip;
          in=new DataInputStream(s.getInputStream());out=new DataOutputStream(s.getOutputStream());}
    }
    void add(String s){ui.post(()->log.append(s+"\n"));}
    void status(String s){ui.post(()->status.setText("Stato: "+s));}
    void frame(DataOutputStream out,int type,byte[] data)throws Exception{
        out.writeByte(type); int len=data==null?0:data.length;
        out.writeByte(len&255);out.writeByte((len>>8)&255);out.writeByte((len>>16)&255);out.writeByte((len>>24)&255);
        if(len>0)out.write(data);out.flush();
    }
    static class Packet { int type; byte[] data; Packet(int t,byte[] d){type=t;data=d;} }
    Packet readPacket(DataInputStream in)throws Exception{
        int type=in.readUnsignedByte(); int a=in.readUnsignedByte(),b=in.readUnsignedByte(),c=in.readUnsignedByte(),d=in.readUnsignedByte();
        int len=a|(b<<8)|(c<<16)|(d<<24); if(len<0||len>70000)throw new IOException("Frame non valido");
        byte[] data=new byte[len];in.readFully(data);return new Packet(type,data);
    }
    void addPeer(Socket s,String peerName,String peerIp)throws Exception{
        Peer p=new Peer(s,peerName,peerIp);peers.add(p);add("Collegato: "+peerName+" ("+peerIp+")");
        pool.submit(()->reader(p));
    }
    Set<String> localIPs(){
        Set<String> result=new HashSet<String>();
        try{
            Enumeration<NetworkInterface> nets=NetworkInterface.getNetworkInterfaces();
            while(nets!=null && nets.hasMoreElements()){
                NetworkInterface ni=nets.nextElement();
                Enumeration<InetAddress> addrs=ni.getInetAddresses();
                while(addrs.hasMoreElements()){
                    InetAddress a=addrs.nextElement();
                    if(!a.isLoopbackAddress() && a instanceof Inet4Address) result.add(a.getHostAddress());
                }
            }
        }catch(Exception e){}
        return result;
    }
    void handlePrivate(Peer sender,String data){
        String[] parts=data.split("\\n",3);
        if(parts.length<2){add("[Privato] Formato non riconosciuto.");return;}
        String target=parts[0], from=parts.length==3?parts[1]:sender.peerName;
        String msg=parts.length==3?parts[2]:parts[1];
        if(localIPs().contains(target)){
            add("[Privato da "+from+"]: "+msg);
            return;
        }
        Peer dest=null;
        synchronized(peers){for(Peer q:peers)if(q!=sender && q.peerIp.equals(target)){dest=q;break;}}
        if(dest!=null){try{synchronized(dest.out){frame(dest.out,8,data.getBytes("UTF-8"));}add("[Privato] Inoltrato a "+target);}catch(Exception e){add("[Privato] Inoltro fallito: "+e.getMessage());}}
    }
    void reader(Peer p){
        try{
            while(running){
                Packet packet=readPacket(p.in);int t=packet.type;String data=new String(packet.data,"UTF-8");
                if(t==2){String[] x=data.split("\\n",3);if(x.length==3)add(x[1]+": "+x[2]);}
                else if(t==8){handlePrivate(p,data);}
                else if(t==10){String[] x=data.split("\\n",2);if(x.length==2)add("[INFO] "+x[1]);}
            }
        }catch(Exception e){ }
        peers.remove(p);try{p.s.close();}catch(Exception e){} add("Disconnesso: "+p.peerName);
    }
    void handshake(Socket s,boolean outbound)throws Exception{
        s.setTcpNoDelay(true);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
        frame(out,1,(myName+"\n"+sharedCode).getBytes("UTF-8"));
        Packet packet=readPacket(in); if(packet.type!=1){s.close();throw new IOException("Handshake non valido");}
        String[] parts=new String(packet.data,"UTF-8").split("\\n",2);
        if(parts.length<2||!parts[1].equals(sharedCode)){s.close();throw new IOException("Codice errato");}
        addPeer(s,parts[0],s.getInetAddress().getHostAddress());
    }
    void startServer(){
        if(running)return;try{
            myName=name.getText().toString().trim();if(myName.length()==0)myName="Android";
            sharedCode=code.getText().toString();portNum=Integer.parseInt(port.getText().toString());
            running=true;server=new ServerSocket(portNum);
            status("In ascolto sulla porta "+portNum);
            pool.submit(()->{while(running){try{Socket s=server.accept();pool.submit(()->{try{handshake(s,false);}catch(Exception e){add("Connessione rifiutata: "+e.getMessage());}});}catch(Exception e){if(running)status("Server: "+e.getMessage());}}});
        }catch(Exception e){running=false;status("Errore: "+e.getMessage());}
    }
    void connect(){
        final String host=ip.getText().toString().trim();if(host.length()==0){add("Inserisci IP del PC.");return;}
        pool.submit(()->{try{Socket s=new Socket();s.connect(new InetSocketAddress(host,portNum),3000);handshake(s,true);status("Collegato a "+host);}catch(Exception e){add("Connessione fallita: "+e.getMessage());}});
    }
    void send(){
        String msg=message.getText().toString();if(msg.trim().length()==0)return;
        byte[] data=(UUID.randomUUID().toString().replace("-","")+"\n"+myName+"\n"+msg).getBytes();
        int ok=0;synchronized(peers){for(Peer p:new ArrayList<Peer>(peers)){try{synchronized(p.out){frame(p.out,2,data);}ok++;}catch(Exception e){}}}
        add(myName+": "+msg+" (inviato a "+ok+");");message.setText("");
    }
    void makeButton(String txt,Runnable r){Button b=new Button(this);b.setText(txt);root.addView(b);b.setOnClickListener(v->r.run());}
    EditText field(String hint,String val){EditText e=new EditText(this);e.setHint(hint);e.setText(val);root.addView(e);return e;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);ScrollView sc=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(1);root.setPadding(10,10,10,10);sc.addView(root);setContentView(sc);
        TextView title=new TextView(this);title.setText("Chat Locale Multi-PC");root.addView(title);
        name=field("Nome dispositivo",android.os.Build.MODEL);code=field("Codice condiviso","1234");port=field("Porta","5050");
        makeButton("Avvia ascolto",()->startServer());ip=field("IP PC da collegare","");
        makeButton("Connetti a IP",()->connect());message=field("Messaggio","");
        makeButton("Invia messaggio",()->send());
        status=new TextView(this);status.setText("Stato: pronto");root.addView(status);
        log=new TextView(this);log.setText("Chat inizializzata. Avvia ascolto su entrambi i dispositivi prima di connettere.\n");root.addView(log);
    }
    @Override public void onDestroy(){running=false;try{if(server!=null)server.close();}catch(Exception e){}synchronized(peers){for(Peer p:peers)try{p.s.close();}catch(Exception e){}}pool.shutdownNow();super.onDestroy();}
}
package it.chatlocale.android;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    EditText name, code, port, ip, message;
    TextView log, status;
    LinearLayout root;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running=false;
    ServerSocket server;
    final List<Peer> peers = Collections.synchronizedList(new ArrayList<Peer>());
    ExecutorService pool=Executors.newCachedThreadPool();
    String myName="Android", sharedCode="1234";
    int portNum=5050;

    static class Peer {
        Socket s; DataInputStream in; DataOutputStream out; String peerName, peerIp;
        Peer(Socket s,String n,String ip)throws Exception {this.s=s;peerName=n;peerIp=ip;
          in=new DataInputStream(s.getInputStream());out=new DataOutputStream(s.getOutputStream());}
    }
    void add(String s){ui.post(()->log.append(s+"\n"));}
    void status(String s){ui.post(()->status.setText("Stato: "+s));}
    void frame(DataOutputStream out,int type,byte[] data)throws Exception{
        out.writeByte(type); int len=data==null?0:data.length;
        out.writeByte(len&255);out.writeByte((len>>8)&255);out.writeByte((len>>16)&255);out.writeByte((len>>24)&255);
        if(len>0)out.write(data);out.flush();
    }
    static class Packet { int type; byte[] data; Packet(int t,byte[] d){type=t;data=d;} }
    Packet readPacket(DataInputStream in)throws Exception{
        int type=in.readUnsignedByte(); int a=in.readUnsignedByte(),b=in.readUnsignedByte(),c=in.readUnsignedByte(),d=in.readUnsignedByte();
        int len=a|(b<<8)|(c<<16)|(d<<24); if(len<0||len>70000)throw new IOException("Frame non valido");
        byte[] data=new byte[len];in.readFully(data);return new Packet(type,data);
    }
    void addPeer(Socket s,String peerName,String peerIp)throws Exception{
        Peer p=new Peer(s,peerName,peerIp);peers.add(p);add("Collegato: "+peerName+" ("+peerIp+")");
        pool.submit(()->reader(p));
    }
    Set<String> localIPs(){
        Set<String> result=new HashSet<String>();
        try{
            Enumeration<NetworkInterface> nets=NetworkInterface.getNetworkInterfaces();
            while(nets!=null && nets.hasMoreElements()){
                NetworkInterface ni=nets.nextElement();
                Enumeration<InetAddress> addrs=ni.getInetAddresses();
                while(addrs.hasMoreElements()){
                    InetAddress a=addrs.nextElement();
                    if(!a.isLoopbackAddress() && a instanceof Inet4Address) result.add(a.getHostAddress());
                }
            }
        }catch(Exception e){}
        return result;
    }
    void handlePrivate(Peer sender,String data){
        String[] parts=data.split("\\n",3);
        if(parts.length<2){add("[Privato] Formato non riconosciuto.");return;}
        String target=parts[0], from=parts.length==3?parts[1]:sender.peerName;
        String msg=parts.length==3?parts[2]:parts[1];
        if(localIPs().contains(target)){
            add("[Privato da "+from+"]: "+msg);
            return;
        }
        Peer dest=null;
        synchronized(peers){for(Peer q:peers)if(q!=sender && q.peerIp.equals(target)){dest=q;break;}}
        if(dest!=null){try{synchronized(dest.out){frame(dest.out,8,data.getBytes("UTF-8"));}add("[Privato] Inoltrato a "+target);}catch(Exception e){add("[Privato] Inoltro fallito: "+e.getMessage());}}
    }
    void reader(Peer p){
        try{
            while(running){
                Packet packet=readPacket(p.in);int t=packet.type;String data=new String(packet.data,"UTF-8");
                if(t==2){String[] x=data.split("\\n",3);if(x.length==3)add(x[1]+": "+x[2]);}
                else if(t==8){handlePrivate(p,data);}
                else if(t==10){String[] x=data.split("\\n",2);if(x.length==2)add("[INFO] "+x[1]);}
            }
        }catch(Exception e){ }
        peers.remove(p);try{p.s.close();}catch(Exception e){} add("Disconnesso: "+p.peerName);
    }
    void handshake(Socket s,boolean outbound)throws Exception{
        s.setTcpNoDelay(true);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
        frame(out,1,(myName+"\n"+sharedCode).getBytes("UTF-8"));
        Packet packet=readPacket(in); if(packet.type!=1){s.close();throw new IOException("Handshake non valido");}
        String[] parts=new String(packet.data,"UTF-8").split("\\n",2);
        if(parts.length<2||!parts[1].equals(sharedCode)){s.close();throw new IOException("Codice errato");}
        addPeer(s,parts[0],s.getInetAddress().getHostAddress());
    }
    void startServer(){
        if(running)return;try{
            myName=name.getText().toString().trim();if(myName.length()==0)myName="Android";
            sharedCode=code.getText().toString();portNum=Integer.parseInt(port.getText().toString());
            running=true;server=new ServerSocket(portNum);
            status("In ascolto sulla porta "+portNum);
            pool.submit(()->{while(running){try{Socket s=server.accept();pool.submit(()->{try{handshake(s,false);}catch(Exception e){add("Connessione rifiutata: "+e.getMessage());}});}catch(Exception e){if(running)status("Server: "+e.getMessage());}}});
        }catch(Exception e){running=false;status("Errore: "+e.getMessage());}
    }
    void connect(){
        final String host=ip.getText().toString().trim();if(host.length()==0){add("Inserisci IP del PC.");return;}
        pool.submit(()->{try{Socket s=new Socket();s.connect(new InetSocketAddress(host,portNum),3000);handshake(s,true);status("Collegato a "+host);}catch(Exception e){add("Connessione fallita: "+e.getMessage());}});
    }
    void send(){
        String msg=message.getText().toString();if(msg.trim().length()==0)return;
        byte[] data=(UUID.randomUUID().toString().replace("-","")+"\n"+myName+"\n"+msg).getBytes();
        int ok=0;synchronized(peers){for(Peer p:new ArrayList<Peer>(peers)){try{synchronized(p.out){frame(p.out,2,data);}ok++;}catch(Exception e){}}}
        add(myName+": "+msg+" (inviato a "+ok+");");message.setText("");
    }
    void makeButton(String txt,Runnable r){Button b=new Button(this);b.setText(txt);root.addView(b);b.setOnClickListener(v->r.run());}
    EditText field(String hint,String val){EditText e=new EditText(this);e.setHint(hint);e.setText(val);root.addView(e);return e;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);ScrollView sc=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(1);root.setPadding(10,10,10,10);sc.addView(root);setContentView(sc);
        TextView title=new TextView(this);title.setText("Chat Locale Multi-PC");root.addView(title);
        name=field("Nome dispositivo",android.os.Build.MODEL);code=field("Codice condiviso","1234");port=field("Porta","5050");
        makeButton("Avvia ascolto",()->startServer());ip=field("IP PC da collegare","");
        makeButton("Connetti a IP",()->connect());message=field("Messaggio","");
        makeButton("Invia messaggio",()->send());
        status=new TextView(this);status.setText("Stato: pronto");root.addView(status);
        log=new TextView(this);log.setText("Chat inizializzata. Avvia ascolto su entrambi i dispositivi prima di connettere.\n");root.addView(log);
    }
    @Override public void onDestroy(){running=false;try{if(server!=null)server.close();}catch(Exception e){}synchronized(peers){for(Peer p:peers)try{p.s.close();}catch(Exception e){}}pool.shutdownNow();super.onDestroy();}
}

        makeButton("Invia messaggio",()->send());
        status=new TextView(this);status.setText("Stato: pronto");root.addView(status);
        log=new TextView(this);log.setText("Chat inizializzata. Avvia ascolto su entrambi i dispositivi prima di connettere.\n");root.addView(log);
    }
    @Override public void onDestroy(){running=false;try{if(server!=null)server.close();}catch(Exception e){}synchronized(peers){for(Peer p:peers)try{p.s.close();}catch(Exception e){}}pool.shutdownNow();super.onDestroy();}
}
