package com.rafamova.limpiador;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Servicio de accesibilidad que pulsa por el usuario:
 *  - «Forzar detención» + «Aceptar» en la ficha de cada app (Ajustes).
 *  - «Cerrar todo» en la pantalla de apps recientes.
 * Solo actúa cuando el usuario toca un botón de la app.
 */
public class CleanerService extends AccessibilityService {

    static volatile CleanerService instance;

    // Textos que buscamos (sin tildes y en minúsculas)
    private static final String[] BOTON_DETENER = {
            "forzar detencion", "forzar cierre", "force stop", "detener"};
    private static final String[] BOTON_CONFIRMAR = {
            "aceptar", "ok", "si", "forzar detencion", "forzar cierre", "force stop", "detener"};
    private static final String[] BOTON_CERRAR_TODO = {
            "cerrar todo", "cerrar todas", "cerrar todas las apps", "borrar todo",
            "close all", "clear all"};

    private static final int MODO_NADA = 0, MODO_DETENER = 1, MODO_MEMORIA = 2;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::tick;

    private int modo = MODO_NADA;
    private int paso;
    private long inicioPaso;
    private long primerDesactivado;

    // Forzar detención
    private List<String> cola;
    private int indice;
    private ArrayList<String> detenidas, yaParadas, errores;

    // Memoria
    private long memAntes;

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { /* trabajamos por sondeo */ }

    @Override
    public void onInterrupt() { }

    boolean ocupado() {
        return modo != MODO_NADA;
    }

    // ------------------------------------------------------------------
    // FORZAR DETENCIÓN
    // ------------------------------------------------------------------

    void iniciarDetencion(List<String> paquetes) {
        if (ocupado()) return;
        modo = MODO_DETENER;
        cola = new ArrayList<>(paquetes);
        indice = -1;
        detenidas = new ArrayList<>();
        yaParadas = new ArrayList<>();
        errores = new ArrayList<>();
        siguienteApp();
    }

    private void siguienteApp() {
        h.removeCallbacks(tick);
        indice++;
        if (indice >= cola.size()) {
            terminarDetencion();
            return;
        }
        String p = cola.get(indice);
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + p));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            startActivity(i);
        } catch (Exception e) {
            errores.add(nombre(p) + " (no se pudo abrir su ficha)");
            h.post(this::siguienteApp);
            return;
        }
        paso = 1;
        inicioPaso = SystemClock.uptimeMillis();
        primerDesactivado = 0;
        h.postDelayed(tick, 700);
    }

    private void tickDetener(AccessibilityNodeInfo raiz, long t) {
        String p = cola.get(indice);
        boolean enAjustes = raiz != null && raiz.getPackageName() != null
                && raiz.getPackageName().toString().contains("settings");

        if (paso == 1) { // esperar el botón «Forzar detención»
            AccessibilityNodeInfo b = enAjustes ? buscar(raiz, BOTON_DETENER, true) : null;
            if (b != null) {
                if (activo(b)) {
                    if (b.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        paso = 2;
                        inicioPaso = SystemClock.uptimeMillis();
                        h.postDelayed(tick, 500);
                        return;
                    }
                } else {
                    // Ajustes a veces lo muestra desactivado un instante mientras comprueba
                    long ahora = SystemClock.uptimeMillis();
                    if (primerDesactivado == 0) primerDesactivado = ahora;
                    if (ahora - primerDesactivado > 1500) {
                        yaParadas.add(nombre(p));
                        siguienteApp();
                        return;
                    }
                }
            }
            if (t > 9000) {
                errores.add(nombre(p) + " (no encontré el botón «Forzar detención»)");
                siguienteApp();
                return;
            }
        } else if (paso == 2) { // confirmar el diálogo
            AccessibilityNodeInfo ok = null;
            if (raiz != null) {
                List<AccessibilityNodeInfo> l = raiz.findAccessibilityNodeInfosByViewId("android:id/button1");
                if (l != null && !l.isEmpty()) ok = l.get(0);
                if (ok == null) ok = buscar(raiz, BOTON_CONFIRMAR, false);
            }
            if (ok != null && ok.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                paso = 3;
                inicioPaso = SystemClock.uptimeMillis();
                h.postDelayed(tick, 600);
                return;
            }
            if (t > 6000) {
                errores.add(nombre(p) + " (no apareció la confirmación)");
                siguienteApp();
                return;
            }
        } else if (paso == 3) { // comprobar que se ha detenido
            AccessibilityNodeInfo b = enAjustes ? buscar(raiz, BOTON_DETENER, true) : null;
            if ((b != null && !activo(b)) || t > 2500) {
                detenidas.add(nombre(p));
                siguienteApp();
                return;
            }
        }
        h.postDelayed(tick, 300);
    }

    private void terminarDetencion() {
        modo = MODO_NADA;
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(MainActivity.EXTRA_TIPO, MainActivity.TIPO_DETENER);
        i.putStringArrayListExtra("detenidas", detenidas);
        i.putStringArrayListExtra("yaParadas", yaParadas);
        i.putStringArrayListExtra("errores", errores);
        startActivity(i);
    }

    // ------------------------------------------------------------------
    // LIBERAR MEMORIA
    // ------------------------------------------------------------------

    void iniciarMemoria(long memoriaAntes) {
        if (ocupado()) return;
        modo = MODO_MEMORIA;
        memAntes = memoriaAntes;
        paso = 11;
        inicioPaso = SystemClock.uptimeMillis();
        performGlobalAction(GLOBAL_ACTION_RECENTS);
        h.postDelayed(tick, 900);
    }

    private void tickMemoria(AccessibilityNodeInfo raiz, long t) {
        if (paso == 11) { // buscar «Cerrar todo»
            AccessibilityNodeInfo b = raiz != null ? buscar(raiz, BOTON_CERRAR_TODO, true) : null;
            if (b != null && b.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                paso = 12;
                inicioPaso = SystemClock.uptimeMillis();
                h.postDelayed(tick, 1800);
                return;
            }
            if (t > 4500) {
                boolean vacio = raiz != null && contieneTexto(raiz, "recientes");
                performGlobalAction(GLOBAL_ACTION_BACK);
                terminarMemoria(false, vacio);
                return;
            }
            h.postDelayed(tick, 300);
        } else if (paso == 12) {
            terminarMemoria(true, false);
        }
    }

    private void terminarMemoria(boolean cerradas, boolean noHabia) {
        modo = MODO_NADA;
        h.removeCallbacks(tick);
        h.postDelayed(() -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra(MainActivity.EXTRA_TIPO, MainActivity.TIPO_MEMORIA);
            i.putExtra("cerradas", cerradas);
            i.putExtra("noHabia", noHabia);
            i.putExtra("antes", memAntes);
            i.putExtra("despues", memoriaLibre(this));
            startActivity(i);
        }, 600);
    }

    // ------------------------------------------------------------------
    // Utilidades
    // ------------------------------------------------------------------

    private void tick() {
        if (modo == MODO_NADA) return;
        AccessibilityNodeInfo raiz = null;
        try {
            raiz = getRootInActiveWindow();
        } catch (Exception ignored) { }
        long t = SystemClock.uptimeMillis() - inicioPaso;
        try {
            if (modo == MODO_DETENER) tickDetener(raiz, t);
            else if (modo == MODO_MEMORIA) tickMemoria(raiz, t);
        } catch (Exception e) {
            if (modo == MODO_DETENER) {
                errores.add(nombre(cola.get(indice)) + " (error: " + e.getClass().getSimpleName() + ")");
                siguienteApp();
            } else {
                terminarMemoria(false, false);
            }
        }
    }

    static long memoriaLibre(android.content.Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem;
    }

    private static String normal(CharSequence cs) {
        if (cs == null) return "";
        String s = Normalizer.normalize(cs.toString(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace("¿", "").replace("?", "").replace("¡", "").replace("!", "")
                .trim().toLowerCase(Locale.ROOT);
        return s;
    }

    /** Busca un nodo cuyo texto sea exactamente uno de los dados. */
    private static AccessibilityNodeInfo buscar(AccessibilityNodeInfo raiz, String[] textos, boolean subirAlPadre) {
        if (raiz == null) return null;
        for (String t : textos) {
            List<AccessibilityNodeInfo> l = raiz.findAccessibilityNodeInfosByText(t);
            if (l == null || l.isEmpty()) {
                // buscar también con tildes habituales
                if (t.equals("forzar detencion")) l = raiz.findAccessibilityNodeInfosByText("Forzar detención");
            }
            if (l == null) continue;
            for (AccessibilityNodeInfo n : l) {
                boolean coincide = normal(n.getText()).equals(t) || normal(n.getContentDescription()).equals(t);
                if (!coincide) continue;
                if (n.isClickable()) return n;
                if (subirAlPadre) {
                    AccessibilityNodeInfo p = n.getParent();
                    for (int k = 0; k < 4 && p != null; k++) {
                        if (p.isClickable()) return p;
                        p = p.getParent();
                    }
                    return n; // lo devolvemos igualmente para ver si está activo
                }
            }
        }
        return null;
    }

    private static boolean activo(AccessibilityNodeInfo n) {
        if (!n.isEnabled()) return false;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null && c.getText() != null && !c.isEnabled()) return false;
        }
        return true;
    }

    private static boolean contieneTexto(AccessibilityNodeInfo raiz, String texto) {
        List<AccessibilityNodeInfo> l = raiz.findAccessibilityNodeInfosByText(texto);
        return l != null && !l.isEmpty();
    }

    private String nombre(String paquete) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(paquete, 0)).toString();
        } catch (Exception e) {
            return paquete;
        }
    }
}
