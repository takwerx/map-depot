package com.atakmap.android.mapdepot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The list of content a managed phone must hold, as an MDM types it.
 *
 * One String setting, {@link #PREF_CONTENT}, holds the list. A String because
 * that is what an MDM can always send (an undeclared key is read as one). Items
 * are separated by commas, semicolons or whitespace, and each names its kind:
 *
 * <pre>terrain:US-CA, terrain:US-NV, basemap:usgs-topo</pre>
 *
 * The ids are the ones the depot publishes. They are the same ids the pane
 * shows, so what an operator installs by hand is what an admin can list here.
 * Nothing in this class touches Android or the network: {@link Provisioner}
 * does that, and this class is what tests can hold still.
 */
public final class Provision {

    /** The setting an MDM pushes. Empty or missing turns the feature off. */
    public static final String PREF_CONTENT = "mapdepot.provision";

    /**
     * Boolean. By default content is fetched only on an unmetered network
     * (Wi-Fi), because a managed fleet on mobile data would pay for hundreds
     * of megabytes of terrain nobody asked for in person. True lifts that.
     */
    public static final String PREF_ANY_NETWORK = "mapdepot.provisionAnyNetwork";

    public static final String KIND_TERRAIN = "terrain";
    public static final String KIND_BASEMAP = "basemap";

    /** A list longer than this is a mistake, not a plan; the rest is ignored. */
    public static final int MAX_ITEMS = 64;

    /** What was asked for, and what could not be read. */
    public static final class Wanted {
        public final List<String> terrain = new ArrayList<>();
        public final List<String> basemaps = new ArrayList<>();
        /** Items that did not parse, as typed, so a log can name them. */
        public final List<String> rejected = new ArrayList<>();

        public boolean isEmpty() {
            return terrain.isEmpty() && basemaps.isEmpty();
        }
    }

    /** Reads the setting. Never throws; whatever does not parse is rejected. */
    public static Wanted parse(String raw) {
        final Wanted w = new Wanted();
        if (raw == null)
            return w;
        int n = 0;
        for (String item : raw.split("[\\s,;]+")) {
            if (item.isEmpty())
                continue;
            if (++n > MAX_ITEMS) {
                w.rejected.add(item);
                continue;
            }
            final int colon = item.indexOf(':');
            if (colon <= 0) {
                w.rejected.add(item);
                continue;
            }
            final String kind = item.substring(0, colon).toLowerCase(Locale.US);
            final String id = item.substring(colon + 1);
            if (KIND_TERRAIN.equals(kind) && Depot.validRegionId(id)) {
                addOnce(w.terrain, id);
            } else if (KIND_BASEMAP.equals(kind) && Depot.validSourceId(id)) {
                addOnce(w.basemaps, id);
            } else {
                w.rejected.add(item);
            }
        }
        return w;
    }

    private static void addOnce(List<String> into, String id) {
        for (String have : into)
            if (have.equalsIgnoreCase(id))
                return;
        into.add(id);
    }

    /** Whether a base map is already on the phone. */
    public interface Held {
        boolean basemap(Depot.BaseMap map);
    }

    /** What is left to fetch, and what the depot does not know. */
    public static final class Plan {
        public final List<Depot.Region> regions = new ArrayList<>();
        public final List<Depot.BaseMap> maps = new ArrayList<>();
        /** Listed ids the catalog does not hold, as {@code kind:id}. */
        public final List<String> unknown = new ArrayList<>();

        public boolean isEmpty() {
            return regions.isEmpty() && maps.isEmpty();
        }
    }

    /**
     * Matches the list to the catalog and keeps only what the phone lacks.
     * Region ids are matched without regard to case ({@code us-ca} finds
     * {@code US-CA}), because an admin types them by hand. A region counts as
     * held only when every one of its cells is on the phone at full length,
     * the same test the pane uses.
     */
    public static Plan resolve(Wanted w, List<Depot.Region> regions,
            List<Depot.BaseMap> maps, Map<String, Long> onDevice, Held held) {
        final Plan plan = new Plan();
        for (String id : w.terrain) {
            Depot.Region found = null;
            for (Depot.Region r : regions)
                if (r.id.equalsIgnoreCase(id)) {
                    found = r;
                    break;
                }
            if (found == null) {
                plan.unknown.add(KIND_TERRAIN + ":" + id);
                continue;
            }
            found.measureAgainst(onDevice);
            if (!found.fullyHeld())
                plan.regions.add(found);
        }
        for (String id : w.basemaps) {
            Depot.BaseMap found = null;
            for (Depot.BaseMap m : maps)
                if (m.id.equals(id)) {
                    found = m;
                    break;
                }
            if (found == null) {
                plan.unknown.add(KIND_BASEMAP + ":" + id);
                continue;
            }
            if (!held.basemap(found))
                plan.maps.add(found);
        }
        return plan;
    }
}
