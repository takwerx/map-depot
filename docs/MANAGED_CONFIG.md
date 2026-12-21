# Managed phones: settings an MDM can push

For fleets run through an MDM (for example ATLAS). Map Depot reads its settings from ATAK's
preferences. An MDM that writes ATAK enterprise configuration can set them, and they are
declared in `res/xml/preferences.xml` so the MDM reads the right type for each.

None of these rows shows on the Tool Preferences screen. Each row is hidden and cannot be
tapped. Nothing here changes what a person sees, and nothing here is on by default.

## The settings

| Key | Type | Default | What it does |
|---|---|---|---|
| `mapdepot.baseUrl` | String | `https://mapdepot.takwerx.org` | Depot address. Empty means the default. |
| `mapdepot.nifcRoot` | String | `https://ftp.wildfire.gov/public/incident_specific_maps/` | NIFC incident maps address. |
| `mapdepot.uaswfcRoot` | String | `https://uaswfc.org/ftp/` | UAS WFC address. |
| `mapdepot.provision` | String | empty (off) | Terrain and base maps to install at start. See below. |
| `mapdepot.provisionAnyNetwork` | Boolean | `false` | `true` lets the install run on mobile data. Default is Wi-Fi (unmetered) only. |

## Install content at start (`mapdepot.provision`)

Set `mapdepot.provision` to a list. Map Depot installs what the phone lacks, with nobody at the
screen. Each item is `kind:id`. Separate items with a comma, a semicolon, a space or a new line.

```
terrain:US-CA, terrain:US-NV, basemap:usgs-topo
```

- `terrain:<id>` is a region from the Elevation list (DTED terrain), for example `US-CA`.
  Region ids are not case sensitive.
- `basemap:<id>` is a base map from the Base Maps list, for example `usgs-topo`.
- The ids are the ones in `docs/stable-ids.txt`. A base map that needs the operator's own API key
  (CARTO) is skipped until that key is on the phone.

### What it does

1. It runs once, about five seconds after Map Depot starts (that is, when ATAK starts).
2. With the setting empty it does nothing and makes no network request.
3. It needs a connected, unmetered network. If there is none, it waits for the next start.
   It does not retry in a loop.
4. It asks the depot for the catalog, finds what is missing, and installs it one item at a time.
   It uses the same installers as the pane: the same size and digest checks, the same
   free-space check, and the same resume after a dropped connection.
5. A region counts as installed when every cell of it is on the phone at full size. A partly
   installed region is completed. A complete one is not downloaded again.

### What it never does

- It never deletes. If you remove an item from the list, the item stays on the phone. Remove it
  with the Remove button in the pane.
- It never installs an item that is not in the list.
- It never downloads two things at the same time.
- It never changes a setting.

### Check that it worked

The result is in the Android log, tag `MapDepotProvision`. Lines to expect:
`checking 2 terrain and 1 base map items`, `terrain US-CA: 112 cells added, 0 already held`,
`done: 3 installed, 0 failed`. An id the depot does not hold, or an item that is not written as
`kind:id`, is logged as a warning and ignored. The rest of the list still installs. The pane shows
the same content as installed.

## Ids do not change

A list in the field depends on ids that stay the same. `docs/stable-ids.txt` holds every id that
can be listed. `tools/check_ids.py` compares it with the live catalog and exits 1 if an id has
vanished. A unit test (`ProvisionTest`) checks that every id in the file still parses. An id that
must go is moved to the `# retired` part of that file, with a line in the release notes. It is
never deleted without a note.

## Notes for the MDM

- Typed values: the three address keys and `mapdepot.provision` are strings. `mapdepot.provisionAnyNetwork`
  is a boolean.
- The rows are hidden, not persistent and not selectable on purpose. Do not turn them into text or
  list preferences. Those build a dialog on the plugin context and ATAK closes with a
  `BadTokenException` when a person taps one.
