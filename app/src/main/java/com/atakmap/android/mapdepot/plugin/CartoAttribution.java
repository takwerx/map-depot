package com.atakmap.android.mapdepot.plugin;

import android.util.Pair;

import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.log.Log;
import com.atakmap.map.MapRenderer3;
import com.atakmap.map.layer.Layer;
import com.atakmap.map.layer.ProxyLayer;
import com.atakmap.map.layer.control.AttributionControl;
import com.atakmap.map.layer.raster.AbstractRasterLayer2;
import com.atakmap.map.layer.raster.RasterLayer2;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * The credit CARTO's terms ask for, on the map while a CARTO base map is the
 * one shown.
 *
 * A map source XML has no place for a credit line, so ATAK shows none for the
 * maps Map Depot installs. ATAK does draw a credit line at the bottom of the
 * map for every {@link AttributionControl} registered on a visible layer (its
 * own AttributionWidget). So this registers one on the Mobile imagery layer
 * while that layer's selection is a CARTO map and its card is the one shown.
 * The Mobile layer is a card inside ATAK's "Raster Layers" CardLayer, which
 * draws one card at a time without hiding the others, so the shown card is
 * watched as well as the selection.
 */
final class CartoAttribution implements AttributionControl,
        RasterLayer2.OnSelectionChangedListener,
        ProxyLayer.OnProxySubjectChangedListener {

    private static final String TAG = "MapDepotCredit";

    /** CARTO's own wording, from carto.com/attribution. */
    static final String TEXT = "\u00A9 OpenStreetMap contributors, \u00A9 CARTO";

    private static final Set<Pair<String, String>> CREDIT =
            Collections.singleton(Pair.create(TEXT, ""));

    private final Set<OnAttributionUpdatedListener> listeners =
            Collections.newSetFromMap(
                    new IdentityHashMap<OnAttributionUpdatedListener, Boolean>());

    private volatile MapView mapView;
    private volatile AbstractRasterLayer2 mobile;
    private volatile ProxyLayer cards;
    private boolean registered;

    /** Whether a base map selection is one of CARTO's. */
    static boolean isCarto(String selection) {
        return selection != null && selection.trim().startsWith("CARTO");
    }

    void start(MapView mv) {
        if (mv == null || mobile != null)
            return;
        mapView = mv;
        for (Layer l : mv.getLayers(MapView.RenderStack.MAP_LAYERS)) {
            if (!(l instanceof com.atakmap.android.maps.CardLayer))
                continue;
            for (Layer c : ((com.atakmap.android.maps.CardLayer) l).getLayers()) {
                if (c instanceof AbstractRasterLayer2 && "Mobile".equals(c.getName())) {
                    mobile = (AbstractRasterLayer2) c;
                    cards = (ProxyLayer) l;
                    break;
                }
            }
            if (mobile != null)
                break;
        }
        if (mobile == null) {
            mapView = null;
            Log.w(TAG, "no Mobile imagery layer; CARTO credit not shown");
            return;
        }
        cards.addOnProxySubjectChangedListener(this);
        mobile.addOnSelectionChangedListener(this);
        update();
    }

    void stop() {
        final AbstractRasterLayer2 m = mobile;
        final ProxyLayer c = cards;
        if (m != null && c != null) {
            m.removeOnSelectionChangedListener(this);
            c.removeOnProxySubjectChangedListener(this);
            show(false);
        }
        mobile = null;
        cards = null;
        mapView = null;
    }

    @Override
    public void onSelectionChanged(RasterLayer2 layer) {
        update();
    }

    @Override
    public void onProxySubjectChanged(ProxyLayer layer) {
        update();
    }

    /**
     * Reads the layers without holding this object's lock: ATAK calls the two
     * listeners while holding the layer's own lock, so taking ours first and
     * theirs second here could deadlock against it.
     */
    private void update() {
        final AbstractRasterLayer2 m = mobile;
        final ProxyLayer c = cards;
        if (m != null && c != null)
            show(c.get() == m && isCarto(m.getSelection()));
    }

    private synchronized void show(boolean on) {
        if (on == registered || mapView == null)
            return;
        final MapRenderer3 r = mapView.getRenderer3();
        if (r == null)
            return;
        try {
            if (on)
                r.registerControl(mobile, this);
            else
                r.unregisterControl(mobile, this);
            registered = on;
        } catch (RuntimeException e) {
            Log.w(TAG, "credit control " + (on ? "register" : "unregister") + " failed", e);
        }
    }

    @Override
    public Set<Pair<String, String>> getContentAttribution() {
        return CREDIT;
    }

    @Override
    public synchronized void addOnAttributionUpdatedListener(
            OnAttributionUpdatedListener l) {
        listeners.add(l);
    }

    @Override
    public synchronized void removeOnAttributionUpdatedListener(
            OnAttributionUpdatedListener l) {
        listeners.remove(l);
    }
}
