package com.atakmap.android.mapdepot;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.preference.PreferenceManager;

import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.log.Log;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Installs what {@link Provision#PREF_CONTENT} lists and the phone lacks, once,
 * when Map Depot starts. For phones nobody touches: an MDM sets the list and the
 * content arrives without anyone opening the pane.
 *
 * Deliberately small. It only adds. It never deletes, so a list that drops an
 * item leaves that item on the phone. It runs one download at a time, on the
 * same installers the pane uses, so a download the operator starts by hand
 * queues behind it and the checks (digest, free space, resume) are the ones
 * that already exist. With the setting empty it does nothing and makes no
 * request at all. It does not retry in a loop: a phone with no usable network
 * tries again the next time ATAK starts.
 *
 * Every callback arrives on the main thread, as the installers post them there,
 * so the queue needs no locking.
 */
public final class Provisioner {

    static final String TAG = "MapDepotProvision";

    private final DepotClient client;
    private final RegionInstaller regions;
    private final BaseMapInstaller baseMaps;

    private final Deque<Depot.Region> regionQueue = new ArrayDeque<>();
    private final Deque<Depot.BaseMap> mapQueue = new ArrayDeque<>();
    private boolean running;
    private boolean stopped;
    private int done;
    private int failed;

    public Provisioner(DepotClient client, RegionInstaller regions,
            BaseMapInstaller baseMaps) {
        this.client = client;
        this.regions = regions;
        this.baseMaps = baseMaps;
    }

    /** Begins a pass. Does nothing if one is running or the list is empty. */
    public void start() {
        if (running || stopped)
            return;
        final SharedPreferences prefs = prefs();
        if (prefs == null)
            return;
        final Provision.Wanted wanted = Provision.parse(
                prefs.getString(Provision.PREF_CONTENT, ""));
        for (String bad : wanted.rejected)
            Log.w(TAG, "ignored unreadable item in " + Provision.PREF_CONTENT
                    + ": " + bad);
        if (wanted.isEmpty())
            return;
        if (!networkAllowed(prefs.getBoolean(Provision.PREF_ANY_NETWORK, false))) {
            Log.i(TAG, "no unmetered network; will try again at the next start");
            return;
        }
        running = true;
        Log.i(TAG, "checking " + wanted.terrain.size() + " terrain and "
                + wanted.basemaps.size() + " base map items");
        client.fetchCatalog(new DepotClient.CatalogCallback() {
            @Override
            public void onCatalog(final List<Depot.Region> found, long savedAt) {
                if (savedAt > 0) {
                    // The depot did not answer, and this is the copy saved
                    // earlier. A manifest fetch would fail the same way.
                    finish("depot unreachable");
                    return;
                }
                if (wanted.basemaps.isEmpty()) {
                    plan(wanted, found, java.util.Collections
                            .<Depot.BaseMap> emptyList());
                    return;
                }
                client.fetchBaseMaps(new DepotClient.BaseMapCallback() {
                    @Override
                    public void onBaseMaps(List<Depot.BaseMap> maps, long at) {
                        plan(wanted, found, maps);
                    }

                    @Override
                    public void onError(String message) {
                        finish("base map list failed: " + message);
                    }
                });
            }

            @Override
            public void onError(String message) {
                finish("catalog failed: " + message);
            }
        });
    }

    /** Stops after the transfer in flight. Called when Map Depot unloads. */
    public void stop() {
        stopped = true;
        regionQueue.clear();
        mapQueue.clear();
    }

    private void plan(Provision.Wanted wanted, List<Depot.Region> catalog,
            List<Depot.BaseMap> maps) {
        if (stopped)
            return;
        final Map<String, Long> onDevice = RegionInstaller.scanInstalled();
        final Provision.Plan plan = Provision.resolve(wanted, catalog, maps,
                onDevice, new Provision.Held() {
                    @Override
                    public boolean basemap(Depot.BaseMap map) {
                        return BaseMapInstaller.isInstalled(map);
                    }
                });
        for (String id : plan.unknown)
            Log.w(TAG, "the depot has no " + id);
        regionQueue.addAll(plan.regions);
        for (Depot.BaseMap m : plan.maps) {
            if (m.needsKey() && BaseMapInstaller.keyFor(m.keyProvider).isEmpty()) {
                Log.w(TAG, m.id + " needs an API key on this phone; skipped");
                failed++;
                continue;
            }
            mapQueue.add(m);
        }
        Log.i(TAG, plan.regions.size() + " terrain and " + mapQueue.size()
                + " base maps to fetch");
        next();
    }

    private void next() {
        if (stopped) {
            running = false;
            return;
        }
        final Depot.Region region = regionQueue.poll();
        if (region != null) {
            installRegion(region);
            return;
        }
        final Depot.BaseMap map = mapQueue.poll();
        if (map != null) {
            installMap(map);
            return;
        }
        finish(done + " installed, " + failed + " failed");
    }

    private void installRegion(final Depot.Region region) {
        client.fetchManifest(region, new DepotClient.ManifestCallback() {
            @Override
            public void onManifest(Depot.Manifest manifest) {
                if (stopped) {
                    running = false;
                    return;
                }
                Log.i(TAG, "installing terrain " + region.id);
                regions.install(manifest, new RegionInstaller.Callback() {
                    @Override
                    public void onProgress(int cellsDone, int cellsTotal,
                            long bytesDone, long bytesTotal, String cell) {
                    }

                    @Override
                    public void onSkipped(String key) {
                    }

                    @Override
                    public void onRetry(String key, int attempt, long have) {
                    }

                    @Override
                    public void onRemoved(int removed, int kept, long freed) {
                    }

                    @Override
                    public void onComplete(int installed, int skipped) {
                        Log.i(TAG, "terrain " + region.id + ": " + installed
                                + " cells added, " + skipped + " already held");
                        done++;
                        next();
                    }

                    @Override
                    public void onError(String message) {
                        Log.w(TAG, "terrain " + region.id + " failed: "
                                + message);
                        failed++;
                        // The operator pressed Cancel in the pane: that is a
                        // choice, so the rest waits for the next start.
                        if (RegionInstaller.CANCELLED.equals(message))
                            stop();
                        next();
                    }
                });
            }

            @Override
            public void onError(String message) {
                Log.w(TAG, "terrain " + region.id + " manifest failed: "
                        + message);
                failed++;
                next();
            }
        });
    }

    private void installMap(final Depot.BaseMap map) {
        Log.i(TAG, "installing base map " + map.id);
        baseMaps.install(map, new BaseMapInstaller.Callback() {
            @Override
            public void onInstalled(Depot.BaseMap m, java.io.File dest) {
                done++;
                next();
            }

            @Override
            public void onRemoved(Depot.BaseMap m) {
            }

            @Override
            public void onError(Depot.BaseMap m, String message) {
                Log.w(TAG, "base map " + m.id + " failed: " + message);
                failed++;
                next();
            }
        });
    }

    private void finish(String summary) {
        running = false;
        Log.i(TAG, "done: " + summary);
    }

    private static SharedPreferences prefs() {
        final MapView mv = MapView.getMapView();
        return mv == null ? null
                : PreferenceManager.getDefaultSharedPreferences(mv.getContext());
    }

    /**
     * Unmetered unless the admin lifted the limit. A phone with no active
     * network fails both, and a check that throws counts as "not allowed",
     * since the safe answer for an unattended download is to wait.
     */
    @SuppressWarnings("deprecation")
    private static boolean networkAllowed(boolean anyNetwork) {
        try {
            final MapView mv = MapView.getMapView();
            if (mv == null)
                return false;
            final ConnectivityManager cm = (ConnectivityManager) mv.getContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            final NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected())
                return false;
            return anyNetwork || !cm.isActiveNetworkMetered();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
