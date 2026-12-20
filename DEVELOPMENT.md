# Developing SeaBathy

How the app is put together and the technical details behind its features. For using the
app, see the [README](README.md). For building, signing and the device test, see
[BUILD_AND_TEST.md](BUILD_AND_TEST.md).

## Project layout

    app/src/main/kotlin/au/opendepth/app/
      MainActivity.kt   screen coordination and lifecycle
      backup/           backup and restore of waypoints, routes, tracks and settings;
                        sync between devices through the backup folder (SyncFile, SyncMerge)
      conditions/       sea conditions: WeatherEngine (what to download and when, one at
                        a time, retries; SpotRules, WeatherReadings), the download client,
                        CallBudget (the free forecast service's limits), BackupForecast,
                        cache, map layers, the shore cut (coastline), good-weather alerts
      data/             waypoint, layer and data-source persistence
      diagnostics/      shareable debug log and resource tracking
      download/         offline tile downloads (foreground service, retries)
      fishing/          structure finder, drift planner, chartplotter export
      gdal/             native GDAL path for large surveys and BigTIFFs
      geotiff/          GeoTIFF decoding, projections, depth grids, palettes,
                        relief shading
      location/         location providers (GPS, network, fused) and the first position
      map/              map style, overlay stack, tools and depth queries
      model/            plain data types
      nav/              routes, live navigation, boat profile, alarms
      settings/         preferences, quality levels and XYZ tile presets
      storage/          imports and GPX export
      terrain/          3D view host (WebView, bridge, depth-grid sampling)
      tides/            tide download, cache, curve and screen
      tiles/            loopback tile server for GDAL and MBTiles layers
      track/            track recording
      ui/               panels, dialogs and view binding
      util/             small shared helpers
    app/src/main/java/com/seabathy/bathypicker/core/
                        the high-detail depths engine (from BathyPicker); World.java
                        adds the sources outside Australia, Lerc2.java reads LERC tiles
    app/src/main/assets/
                        marine park zones, names and boat ramps (zones/), buoys and
                        beacons (navmarks/), fishing layers (fishing/), the Queensland
                        tide station list (tides/), the high-detail survey lists
                        (bathypicker/), the 3D viewer (terrain3d/), the built-in world
                        coastline, map fonts, the PROJ database, licenses.txt
    app/src/github/     what only the GitHub build has (its storage permissions)
    terrain3d-web/      source of the bundled 3D viewer (three.js, esbuild)
    tools/              scripts that build the bundled data files (see below)

## Quick start

Needs JDK 21 and the Android SDK (platform 36), with `sdk.dir` set in `local.properties`.
Gradle, the Android Gradle Plugin and Kotlin come with the wrapper. The app targets Android 16
(API 36), as Google Play requires.

    ./gradlew testGithubDebugUnitTest   # unit tests
    ./gradlew assembleGithubDebug       # app/build/outputs/apk/github/debug/app-github-debug.apk

The 3D viewer is prebuilt into `app/src/main/assets/terrain3d/`. After changing
`terrain3d-web/src/`, rebuild it with Node 18 or newer:

    cd terrain3d-web
    npm install
    npm run build

## GeoTIFF support

- One band becomes a depth layer that can be recoloured; three or four bands, or a palette
  image, become an imagery overlay.
- Coordinate systems: geographic WGS84, NAD83, GDA94 and GDA2020 (EPSG:4326, 4269, 4283,
  4979, 7844), Web Mercator (EPSG:3857), WGS84 UTM (EPSG:326xx and 327xx), and the GDA94 and
  GDA2020 MGA zones (EPSG:28348–28358 and 7846–7859). Others are rejected at import with a
  message asking for the file to be reprojected.
- Compression: none, LZW, Deflate and PackBits, striped or tiled.
- Rasters rotated relative to north are not supported.
- Depths can be negative-down or positive-down; an all-positive raster is treated as
  soundings and flipped.
- `GDAL_NODATA` is honoured, as are NaN and large float sentinels.

### Large files

Each import is routed by size and format:

- **Classic TIFFs under about 300 MB uncompressed** are read in Kotlin
  (`GeoTiffReader`, `TiffBlockReader`). The reader parses the header and tag tables from
  disk and decodes one strip or tile at a time, so the file is never loaded whole. The
  result is resampled to the GeoTIFF quality setting (1024 to 4096 px on the long edge)
  and kept in memory as one depth layer.
- **BigTIFFs, larger classic TIFFs and files with tiles or strips over 16 MB** go to
  native GDAL (`GdalDepthImporter`). GDAL
  opens the file by its real path (see `RealPathResolver`), and `GdalTileSource` and
  `GdalTileCache` render Web Mercator tiles on demand. `LocalTileServer`, a loopback HTTP
  server, hands them to MapLibre like any other raster source, so a survey of many
  gigabytes is never decoded in full.

A colour change empties the layer's colour tile cache on disk (`GdalTileSource.clearCache`)
and re-adds the layer with a new tile URL. While a layer's colours or relief light follow the
screen ("Colours fit: the depths on screen", "Light from: Auto"; see `ScreenRampFollower`),
`GdalTileSource.setColourCaching(false)` keeps the colour tile cache on disk off instead, so a
refit every few pans neither empties nor refills it; depths and shading stay cached in memory
and in the values cache, so a refit only repaints. Turning both off empties the cache and turns
it back on. The relief shading in memory is keyed by its strength and light direction
(`GdalTileSource.shadeKey`).

### Native GDAL

`app/libs/gdal-3.7.0.aar` is GDAL 3.7.0 built with
[GDAL4Android](https://github.com/kikitte/GDAL4Android) at commit `efebe20`, using its
`docker/Dockerfile_16kb` (Android NDK r28) so the libraries are 16 KB page-aligned. It is
committed to the repository so a fresh clone builds with no NDK step. It has no Maven coordinates, so it is a local file
dependency in `app/build.gradle.kts`. It includes native libraries for `arm64-v8a` and
`x86_64` only; on other ABIs the GDAL path is unavailable and the Kotlin reader handles
what it can.

To update it, rebuild it the same way (or with `tools/build-gdal.sh` on the `fdroid`
branch), replace the AAR and change the file name in `app/build.gradle.kts` to match.

## Permissions

| Permission | Used for |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Online maps and data; pausing downloads while offline |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` | Offline downloads in the background, with a progress notification; good-weather alerts |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Locate, follow, tracks and navigation |
| `ACCESS_MEDIA_LOCATION` | Reading where a gallery photo was taken, for a waypoint from a photo |
| `VIBRATE` | Navigation and anchor alarms |
| `FOREGROUND_SERVICE_LOCATION` | Track recording and the anchor alarm keep running with the screen off |
| `USE_FULL_SCREEN_INTENT`, `WAKE_LOCK` | The anchor alarm can wake the screen when the anchor drags |

The good-weather alert's check runs with Android's WorkManager every 4 hours (only with a
connection, not on low battery). It needs no location permission: it checks the places the
user picked, or the last position the app saw.

The Google Play build has no storage permissions (Google Play restricts them). The GitHub
build adds them (`app/src/github/AndroidManifest.xml`, "All files access") so offline maps
can be saved to `SeaBathy/OfflineDownloads`. Without All files access (always on the Play
build, and on the GitHub build when the user hasn't allowed it) offline maps go to
`Download/SeaBathy` on Android 11 and later (an app may write its own files there), or to the
app's own folder under `Android/data` before that: see `offlineFolderFor` and
`offlineDownloadsDir` in `TileDownloadRunner.kt`. Check offline downloads on the Play build,
and on the GitHub build with the access both on and off. Surveys and charts are picked with the system
file picker, and Android won't let the app reopen a picked file by its path. So:

- **Big GeoTIFFs (over 300 MB) and BigTIFFs** are read **in place**, at any size, never copied:
  the app keeps the picked document open and GDAL reads it through a small native virtual file
  system, `/vsiseabathyfd/` ([`seabathy_fd_vsi.c`](app/src/main/cpp/seabathy_fd_vsi.c),
  [`DescriptorPaths`](app/src/main/kotlin/au/opendepth/app/storage/DescriptorPaths.kt)).
  After a restart the layer reopens the same way from its saved URI grant.
- **Smaller GeoTIFFs** are copied once into `files/surveys` (quick, and the in-memory Kotlin
  reader needs a normal file); **MBTiles** into `files/mbtiles`. Removing the layer removes
  the copy.

When the app can open the picked file by its real path (older Android versions), it reads it
there instead. See
[`GeoTiffImporter`](app/src/main/kotlin/au/opendepth/app/storage/GeoTiffImporter.kt) and
[`RealPathResolver`](app/src/main/kotlin/au/opendepth/app/storage/RealPathResolver.kt).

## The forecast service's limits

The forecast comes from Open-Meteo's free service, which allows each internet address 600 calls
a minute, 5,000 an hour and 10,000 a day, and counts every point of a request as a call. The
sea forecast and the wind are two services there, each counted on its own (the minute's limit
too): one area is up to 256 calls of each. The app is built never to use that up by itself:

- Whether a newer forecast is out is asked first (`ConditionsClient.latestRunMillis`: a few
  small status files that cost no calls). Nothing is downloaded on the off-chance; a newer run
  is fetched once the saved copy is four hours old, and "Update now" with nothing newer out
  keeps what's saved. A normal day is about five downloads.
- The status files watched are those of the models in use. The waves and currents come from the
  same models everywhere; the wind's "best match" differs by region (the European model round
  Australia, the American one round the Americas, the German one round Europe), so the app asks
  once which it is at the spot (`windModelAt`) and watches that one. Watching another model's
  file fetches each new wind run one run late.
- Only what has a newer run is downloaded. The wind models bring out a run every 6 hours, the
  wave model every 12 and the currents every 24. When only the wind is new, only the wind is
  asked for and laid over the sea values saved (`ConditionsClient.windOver`, decided by
  `WeatherEngine.seaIsLatest`): two sea downloads a day in place of six for an app left open
  all day. Every download asks 12 hours beyond the days wanted (`KEEP_HOURS`, no extra calls),
  so the sea values kept still reach the days wanted when the next wave run is due. A boat
  somewhere new, a backup forecast on show, or anything not known about the sea models' runs
  downloads everything; so does a wind-only request that fails.
- Map and spot downloads (and wind-only updates and the backup) ask for 48 hours before now
  (`ConditionsClient.MAP_PAST_HOURS`, `past_hours=48`) for the time bar's hindcast (`TimeLine`);
  the alerts' checks keep 3 (`PAST_HOURS`). 48 back and at most 205 ahead stay under two weeks, so
  the calls are the same (one a point), but each area's forecast arrays are about 23% longer on
  the phone. Areas saved before get the past hours at their next normal update; nothing is
  downloaded again for it. A wind-only update lays the kept sea values in by time
  (`ForecastGrid.withSeaFrom`), so hours the kept forecast lacks have wind and no sea values.
- Every request goes through `CallBudget`, which paces them inside the minute, refuses to start
  a download that doesn't fit in the hour or the day (automatic ones stop at about 60% of the
  day, leaving the rest for the user's own taps), and remembers what was spent across restarts.
- A "too many requests" answer names its limit; nothing more is sent until it has passed.
- When Open-Meteo can't be had and what's saved is old or running out, `BackupForecast` takes
  over: NOAA GFS wind and WaveWatch III waves from PacIOOS, a whole area in one request each.
  It is coarser, with no gusts, currents or sea temperature, and is shown as the backup. When
  only the sea forecast is out (its limit reached, say) the main service's wind is kept, gusts
  and all, and just the waves are the backup's.
- The wind outlook (Settings > Sea conditions > Wind to 16 days, off by default; `WindOutlook`,
  `ConditionsClient.windOutlook`) is a separate request on its own 8 x 8 grid: 64 calls of the
  wind service, 3 variables every 3 hours (`temporal_resolution=hourly_3`) from the forecast's
  last 3-hour step to 16 days ahead less 3 hours (the service refuses an end past its reach). The
  span is held to 14 days, as the service counts a request over two weeks for a place as more
  than one call. It is fetched for My spot and for areas updated by hand, at most twice a day
  (when missing or over 12 hours old), after the main forecast; a failure waits 1, 2, 4, 8, then
  12 hours. Automatic ones stop at the automatic day cap like the rest; the alert job never asks
  for one. It is kept with each forecast update of the same block while it reaches past it.
  Nothing else reads it: the forecast's end, freshness, alerts and the drift planner are as before.

The wind is asked for over the water (`cell_selection=sea`) on the same points as the sea
forecast. Left to itself the service answers a point near the shore from a cell on land, up to
17 km away, where the wind is much lighter; that and a coarser wind grid had the app reading
3 to 4 knots light within 20 km of the coast. Measured against the model's own sea cells at 48
places off New South Wales, the blend is now within 1.3 knots on average.

Far inland, with no sea within 260 km (as far as the look for the nearest sea reaches), nothing
is downloaded: the area would be all land. The place is remembered until the boat is 30 km from
it, and the box says so.

Testing spends the same allowance, and the emulator shares this computer's address: every fresh
install downloads an area. A day of repeated `pm clear` runs used the whole day's sea forecast
calls on 19 November 2026. Keep the app's data between runs where the test allows.

## The shore

The colours, the flow lines, the arrows and the values box all stop at one shore: the coastline
from the map tiles (`Coastline`), with the built-in outline in any tile that isn't saved yet.

- The map draws the open sea as "ocean" and ends it at a straight line across each harbour, bay
  and river mouth. `SeaWaters` adds the water that joins the ocean (followed one tile inland),
  so harbours and estuaries are sea and lakes and dams are not.
- The values are drawn small and stretched; the shore is cut separately, at the size of the
  screen, for the part of the map on show (`ConditionsFeature.sharpen`).
- On land the box reads the nearest water by that coastline (`SeaMask.nearestSea`), not the
  nearest forecast point.

When changing anything that downloads a forecast, keep it going through `ConditionsClient` (so
it is counted), and run `WeatherEngineTest`: it sails the engine for hours against a fake
service and fails on any download loop.

## Front lines

`conditions/FrontLines.kt` finds fronts in a saved satellite picture (sea temperature, or
chlorophyll on a log10 scale): the values are smoothed (twice past 40,000 cells), their
gradient taken (`gradient` in `ConditionsData.kt`, shared with the temperature breaks map),
and `conditions/Ridges.kt` keeps the cells where the gradient peaks across the front
(non-maximum suppression in four directions), starts lines at cells above the higher of a
floor (0.06 °C/km, 0.015 log10/km) and the sea's 85th percentile, runs them on through cells
above half that, and takes each patch end to end as one line, dropping lines under 8 km and
cells beside a blank. Each line's difference is the median of the raw values about 4 km (or two
cells) either side along the gradient, which grades it: 1, 0.5 and 0.25 °C, or 2, 1.5 and 1.25
times the chlorophyll; a line breaks where one side is land or cloud. The map's line source
has one kind per grade (`front1`-`front3`, `chl1`-`chl3`), and every layer filters on its own
list of kinds (`ContourKinds`), so a new kind never draws in another layer. Fronts don't follow
the time slider.

## Sync between devices

Sync needs no server: it uses the daily backup's folder (`AppBackup.KEY_FOLDER`, any folder the
phone can save to through Android's file picker). In it, the `SeaBathy sync` folder holds:

    device-<deviceId>.json   one per device, written only by that device
    tracks/<trackId>.csv     a finished track's points (TrackCodec lines), written once
    photos/<name>.jpg        waypoint and catch photos, by their file name (random UUIDs)

A device file (`backup/SyncFile.kt`) is JSON: `format` (1), `app` ("android"), `device` (a random
id kept in `sync_device_id`), `deviceName` (Build.MODEL unless renamed), `written` (ms), then
`waypoints` and `catches` (whole records, as saved in the app's settings), `tracks` (each track's
summary, with `renamed` and `updated`), and `waypointsDeleted`, `catchesDeleted`, `tracksDeleted`
(id to the ms it was deleted). Fields a reader doesn't know are ignored; a newer `format` is left
alone until the app is updated. The file's name is the device's key in the folder: a file whose
`device` field says something else (renamed or copied by hand) is read as the device its name
says (`SyncFile.found`), except a copy of this device's own file, which is not taken in. That
copy, and a damaged, too big or too slow file, is listed under Backup and restore's devices with
why it can't be read (and Forget), never skipped unsaid. Files are written under an
`unfinished-` name and renamed once whole; ones left over a day are cleared.

Change times: `WaypointStore` and `CatchStore` remember each record as loaded or saved, and
`save()` stamps `updated` on any that changed, whichever editor changed it; `remove()` and
`TrackStore.delete` note the deletion in `data/SyncTombstones` (`sync_deleted`, kept 180 days).
`backup/SyncMerge.kt` (pure, unit-tested) keeps the newest version of each id: an edit by
`updated` (else `created`, else 0; a track by the latest of `updated`, `renamed` and its end), a
deletion by when it was deleted; equal times go to the higher device id, then to the deletion, so
every device reaches the same result in any order. A conflict is a record changed here since the
last import (`sync_last_import`) whose newer version came from another device; it is reported, and
the newer one kept. Learned deletions are written into this device's file for the others. Clock
differences between devices are accepted: phones keep network time.

`backup/SyncFeature.kt` reads on resume (at most every 10 minutes) and on Sync now: listing and
reading run off the main thread with a time limit per file, the merge off it too, and the result
is applied on the main thread only when no waypoint or catch editor is open (and only if nothing
changed meanwhile; otherwise it merges again). Photos are taken only with plain names, a JPEG
start and under 10 MB. Writing is WorkManager work (`sync-export`) queued when the app leaves the
screen; it reads the phone's data and changes nothing but `sync_last_export`, and never writes the
track being recorded. Remote photos and track points no device names are deleted after 30 days. All `sync_*`
settings stay out of backups (`AppBackup.SKIP`). With sync on, daily backups are named
`SeaBathy-backup-YYYY-MM-DD-<tag>.zip` (the first 6 characters of the device id) and each device
prunes only its own. Routes aren't synced.

## Tests

`./gradlew testGithubDebugUnitTest` covers GPX import and export, coordinate parsing and
formatting, great-circle maths, the depth ramp, relief shading, route depth checks, live
navigation (cross-track, arrival, VMG, ETA, fuel), tide curves, units, 3D grid sampling,
TIFF format routing, download retries and file naming, polite tile downloading (against a
local test server), and the Kotlin GeoTIFF reader. For the sea conditions it covers the
forecast and satellite readers, the call budget, the backup forecast, the update rules run
for hours against a fake service, which saved areas are kept or removed, the freshness dot,
where an inland spot's area goes, reading the coastline from map tiles, front lines and the
ridges they follow, and the
good-weather alert's rules (limits, hours, what's new and what's gone). The
GeoTIFF tests build small synthetic rasters at test time (`SyntheticGeoTiff`), so no
sample data is checked in.

The native GDAL code (`GdalSupport`, `GdalTileSource`, `GdalTileCache` and most of
`GdalDepthImporter`) can't be loaded by the JVM test runner, so it is checked on a device
with the smoke test in [BUILD_AND_TEST.md](BUILD_AND_TEST.md). Its WKT-to-EPSG parsing is
plain Kotlin and has its own test (`GdalDepthImporterWktTest`).

## Bundled data files

The data files in `app/src/main/assets` are built by the scripts in `tools/` (each script's
first lines say how to run it). Downloads are cached in a folder kept outside the repository,
and the output files are then copied into the assets:

- `tools/zones/fetch_capad.py`, then `tools/zones/build_zones.py`: `zones/zones.geojson`, the
  marine park zones. The build stops if a no-take zone is lost, and checks the zone class at a
  few places that once went wrong. `tools/zones/build.py`: `zones/places.geojson` (reef and
  island names) and `zones/ramps.geojson` (boat ramps).
- `tools/navmarks/build.py`, then `tools/navmarks/export_app.py`: `navmarks/navmarks.geojson`
  and `navmarks/navlines.geojson` (buoys and beacons). The source files are downloads named in
  `build.py`.
- `tools/fishing_layers/build_fishing_layers.py`: `fishing/*.geojson`.
- `tools/msq_tide_index.py`: `tides/msq_stations.json`.
- `tools/build_ne_land.py`: `ne_land.bin`, the built-in world coastline, from Natural Earth's
  1:10m land (version 5.1.2), in the format `Coastline.landPolygons()` reads.

The web app ships the same `zones.geojson`; keep the two copies identical. The map font glyphs
(`glyphs/Open Sans Regular/`, ranges 0-255, 256-511 and 8192-8447) are prebuilt MapLibre glyph
files of Open Sans.

## F-Droid

F-Droid builds every app from source, including native code. Its releases come from the
`fdroid` branch (tags `fdroid-vX.Y.Z`): there `tools/build-gdal.sh` builds GDAL from source and
`fdroid/com.seabathy.app.yml` is the recipe. `main` is the GitHub and Google Play build; each
F-Droid release is a commit on top of the matching `main` release.
