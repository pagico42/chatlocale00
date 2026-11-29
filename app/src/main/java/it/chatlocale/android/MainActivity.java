package it.chatlocale.android;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import android.graphics.Color;

public class MainActivity extends Activity {
    EditText name, code, port, ip, message;
    TextView log, status;
    LinearLayout root;

    void addLabel(String s) {
        TextView t = new TextView(this); t.setText(s); root.addView(t);
    }
    EditText field(String hint, String value) {
        EditText e = new EditText(this); e.setHint(hint); e.setText(value);
        root.addView(e); return e;
    }
    Button button(String text) {
        Button b = new Button(this); b.setText(text); root.addView(b); return b;
    }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(12,12,12,12); scroll.addView(root); setContentView(scroll);
        addLabel("Chat Locale Multi-PC — versione Android");
        name = field("Nome dispositivo", android.os.Build.MODEL);
        code = field("Codice condiviso", "1234");
        port = field("Porta", "5050");
        ip = field("IP PC da collegare", "");
        Button connect = button("Aggiungi PC (funzione da completare)");
        message = field("Messaggio", "");
        button("Invia (motore da completare)");
        status = new TextView(this); status.setText("Stato: progetto iniziale"); root.addView(status);
        log = new TextView(this); log.setTextColor(Color.BLACK);
        log.setText("Chat\n\nStarter UI. Il protocollo di rete non è ancora implementato.");
        root.addView(log);
    }
}
