package com.rafamova.limpiador;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    static final String EXTRA_TIPO = "tipo";
    static final int TIPO_DETENER = 1, TIPO_MEMORIA = 2;

    private TextView estado;
    private ListView lista;
    private final List<String> paquetes = new ArrayList<>();
    private final List<String> nombres = new ArrayList<>();
    private SharedPreferences prefs;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.main);
        prefs = getSharedPreferences("ajustes", MODE_PRIVATE);
        estado = findViewById(R.id.status);
        lista = findViewById(R.id.lista);
        lista.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        lista.setOnItemClickListener((parent, view, pos, id) -> guardarSeleccion());

        findViewById(R.id.btnDetener).setOnClickListener(v -> forzarDetencion());
        findViewById(R.id.btnMemoria).setOnClickListener(v -> liberarMemoria());
        findViewById(R.id.btnCerrar).setOnClickListener(v -> cerrarApp());

        cargarApps();
        mostrarResultado(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        mostrarResultado(intent);
    }

    // ------------------------------------------------------------------
    // Lista de apps
    // ------------------------------------------------------------------

    private void cargarApps() {
        PackageManager pm = getPackageManager();
        Set<String> evitar = new HashSet<>();
        evitar.add(getPackageName());
        // No tocar el teclado ni la pantalla de inicio en uso
        try {
            String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null) {
                ComponentName cn = ComponentName.unflattenFromString(ime);
                if (cn != null) evitar.add(cn.getPackageName());
            }
        } catch (Exception ignored) { }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) evitar.add(ri.activityInfo.packageName);
        } catch (Exception ignored) { }

        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, String> mapa = new LinkedHashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            String p = ai.packageName;
            if (evitar.contains(p) || mapa.containsKey(p)) continue;
            boolean sistema = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
            if (sistema) continue; // solo apps instaladas por el usuario
            mapa.put(p, ai.loadLabel(pm).toString());
        }
        List<Map.Entry<String, String>> orden = new ArrayList<>(mapa.entrySet());
        Collections.sort(orden, (a, c) -> a.getValue().toLowerCase(Locale.ROOT)
                .compareTo(c.getValue().toLowerCase(Locale.ROOT)));
        paquetes.clear();
        nombres.clear();
        for (Map.Entry<String, String> e : orden) {
            paquetes.add(e.getKey());
            nombres.add(e.getValue());
        }
        lista.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_multiple_choice, nombres));
        Set<String> quitadas = prefs.getStringSet("quitadas", new HashSet<>());
        for (int k = 0; k < paquetes.size(); k++) {
            lista.setItemChecked(k, !quitadas.contains(paquetes.get(k)));
        }
        ((TextView) findViewById(R.id.cabecera)).setText("Apps que se detendrán (" + paquetes.size()
                + "). Toca una para quitarla o ponerla:");
    }

    private void guardarSeleccion() {
        Set<String> quitadas = new HashSet<>();
        for (int k = 0; k < paquetes.size(); k++) {
            if (!lista.isItemChecked(k)) quitadas.add(paquetes.get(k));
        }
        prefs.edit().putStringSet("quitadas", quitadas).apply();
    }

    private List<String> seleccionadas() {
        List<String> r = new ArrayList<>();
        for (int k = 0; k < paquetes.size(); k++) {
            if (lista.isItemChecked(k)) r.add(paquetes.get(k));
        }
        return r;
    }

    // ------------------------------------------------------------------
    // Botón 1: Forzar detención
    // ------------------------------------------------------------------

    private void forzarDetencion() {
        List<String> sel = seleccionadas();
        if (sel.isEmpty()) {
            dialogo("⚠️ Forzar detención", "No hay ninguna app marcada en la lista.");
            return;
        }
        CleanerService s = CleanerService.instance;
        if (s == null) {
            pedirPermiso();
            return;
        }
        if (s.ocupado()) {
            Toast.makeText(this, "Ya hay una limpieza en marcha…", Toast.LENGTH_SHORT).show();
            return;
        }
        estado.setText("⏳ Forzando la detención de " + sel.size() + " apps… No toques la pantalla.");
        Toast.makeText(this, "Forzando detención de " + sel.size() + " apps…", Toast.LENGTH_SHORT).show();
        s.iniciarDetencion(sel);
    }

    // ------------------------------------------------------------------
    // Botón 2: Liberar memoria
    // ------------------------------------------------------------------

    private void liberarMemoria() {
        long antes = CleanerService.memoriaLibre(this);
        // Cierra los procesos en segundo plano que Android nos deja cerrar
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        int fallos = 0;
        for (String p : paquetes) {
            try {
                am.killBackgroundProcesses(p);
            } catch (Exception e) {
                fallos++;
            }
        }
        System.gc();
        Runtime.getRuntime().gc();

        CleanerService s = CleanerService.instance;
        if (s != null && !s.ocupado()) {
            estado.setText("⏳ Liberando memoria (cerrando apps recientes)…");
            s.iniciarMemoria(antes);
            return;
        }
        // Sin el permiso de accesibilidad solo podemos hacer la parte básica
        final int f = fallos;
        estado.setText("⏳ Liberando memoria…");
        h.postDelayed(() -> {
            long despues = CleanerService.memoriaLibre(this);
            String msg = textoMemoria(antes, despues)
                    + "\n\nSolo se ha hecho la limpieza básica. Para cerrar también las apps "
                    + "recientes, activa el permiso de accesibilidad (botón «Forzar detención» te guía).";
            if (f > 0) msg += "\n\nErrores al cerrar procesos: " + f;
            String titulo = f > 0 ? "⚠️ Liberar memoria: con errores" : "⚠️ Liberar memoria: hecho a medias";
            estado.setText(titulo);
            dialogo(titulo, msg);
        }, 1500);
    }

    // ------------------------------------------------------------------
    // Botón 3: Cerrar app
    // ------------------------------------------------------------------

    private void cerrarApp() {
        estado.setText("✅ Cerrando la app…");
        Toast.makeText(this, "✅ Limpiador Rápido cerrado correctamente", Toast.LENGTH_SHORT).show();
        h.postDelayed(() -> {
            finishAndRemoveTask();
            Process.killProcess(Process.myPid());
            System.exit(0);
        }, 400);
    }

    // ------------------------------------------------------------------
    // Resultados
    // ------------------------------------------------------------------

    private void mostrarResultado(Intent i) {
        if (i == null) return;
        int tipo = i.getIntExtra(EXTRA_TIPO, 0);
        i.removeExtra(EXTRA_TIPO);
        if (tipo == TIPO_DETENER) {
            ArrayList<String> ok = lista(i, "detenidas");
            ArrayList<String> ya = lista(i, "yaParadas");
            ArrayList<String> err = lista(i, "errores");
            StringBuilder sb = new StringBuilder();
            sb.append("Detenidas ahora: ").append(ok.size());
            sb.append("\nYa estaban detenidas: ").append(ya.size());
            sb.append("\nCon error: ").append(err.size());
            if (!err.isEmpty()) {
                sb.append("\n\nErrores:");
                for (String e : err) sb.append("\n• ").append(e);
            }
            if (!ok.isEmpty()) {
                sb.append("\n\nDetenidas:");
                for (String e : ok) sb.append("\n• ").append(e);
            }
            String titulo = err.isEmpty() ? "✅ Forzar detención: todo bien"
                    : "⚠️ Forzar detención: " + err.size() + " errores";
            estado.setText(titulo + "\n" + ok.size() + " detenidas, " + ya.size()
                    + " ya paradas, " + err.size() + " con error.");
            dialogo(titulo, sb.toString());
        } else if (tipo == TIPO_MEMORIA) {
            boolean cerradas = i.getBooleanExtra("cerradas", false);
            boolean noHabia = i.getBooleanExtra("noHabia", false);
            long antes = i.getLongExtra("antes", 0);
            long despues = i.getLongExtra("despues", 0);
            String titulo;
            String msg;
            if (cerradas) {
                titulo = "✅ Liberar memoria: todo bien";
                msg = "Apps recientes cerradas.\n\n" + textoMemoria(antes, despues);
            } else if (noHabia) {
                titulo = "✅ Liberar memoria: todo bien";
                msg = "No había apps recientes abiertas.\n\n" + textoMemoria(antes, despues);
            } else {
                titulo = "⚠️ Liberar memoria: con errores";
                msg = "No encontré el botón «Cerrar todo» en las apps recientes.\n\n"
                        + textoMemoria(antes, despues);
            }
            estado.setText(titulo);
            dialogo(titulo, msg);
        }
    }

    private static ArrayList<String> lista(Intent i, String clave) {
        ArrayList<String> l = i.getStringArrayListExtra(clave);
        return l != null ? l : new ArrayList<>();
    }

    private static String textoMemoria(long antes, long despues) {
        long a = antes / (1024 * 1024), d = despues / (1024 * 1024);
        long dif = d - a;
        return "Memoria libre antes: " + a + " MB\nMemoria libre ahora: " + d + " MB\n"
                + (dif > 0 ? "Liberados: " + dif + " MB" : "Android no ha liberado más memoria (ya estaba optimizada).");
    }

    private void pedirPermiso() {
        new AlertDialog.Builder(this)
                .setTitle("⚠️ Falta un permiso")
                .setMessage("Para pulsar «Forzar detención» por ti, la app necesita el permiso de accesibilidad.\n\n"
                        + "1. Toca «Abrir ajustes».\n"
                        + "2. Entra en «Aplicaciones instaladas» → «Limpiador Rápido» y actívalo.\n\n"
                        + "Si sale el aviso «Ajuste restringido»: ve a Ajustes → Aplicaciones → "
                        + "Limpiador Rápido → menú ⋮ (arriba a la derecha) → «Permitir ajustes restringidos», "
                        + "y vuelve a intentarlo.")
                .setPositiveButton("Abrir ajustes", (d, w) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Exception e) {
                        Toast.makeText(this, "❌ No se pudieron abrir los ajustes", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void dialogo(String titulo, String msg) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle(titulo)
                .setMessage(msg)
                .setPositiveButton("Aceptar", null)
                .show();
    }
}
