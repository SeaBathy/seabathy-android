<h1 align="center">SeaBathy</h1>

<p align="center"><b>See what's under the boat.</b><br>
Your depth maps in 3D, offline charts, tides and sea conditions. Works anywhere in the world.</p>

<p align="center">
  <img alt="Version 1.6.3" src="https://img.shields.io/badge/version-1.6.3-0f766e">
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white">
  <img alt="GPL-3.0 licence" src="https://img.shields.io/badge/licence-GPL--3.0-blue">
  <img alt="No ads, no tracking" src="https://img.shields.io/badge/ads%20%26%20tracking-none-success">
  <img alt="Not for navigation" src="https://img.shields.io/badge/not%20for-navigation-critical">
</p>

<p align="center">
  <img src="screenshots/3d-depth-100x.jpg" width="250" alt="Hardy Reef in 3D, coloured by depth, with the relief exaggerated 100 times">
  <img src="screenshots/chart.jpg" width="250" alt="Hardy Reef at 10 m, coloured by depth, with the depth at the crosshair">
  <img src="screenshots/3d-depth-10x.jpg" width="250" alt="A reef channel in 3D at 10 times exaggeration, with contour depths">
</p>

SeaBathy turns depth surveys into charts you can read on the water. Load your own
GeoTIFF surveys and MBTiles charts, or download free seabed depths for anywhere in the
world, then see them coloured by depth, fly over them in 3D, plan routes against your
draft and check tides, currents, wind and sea temperature. Everything works offline
once it's on the phone. Free and open source, with no account, ads or tracking.

> **Not for navigation.** SeaBathy is not a nautical chart and must not be used for navigation.
> Its data comes from public sources and can be wrong or out of date. Use official charts and
> proper navigation equipment. See the [terms of use](https://seabathy.com/terms).

**New here?** The [how-to guide](https://seabathy.com/guide) shows the whole path in a few minutes: get free depths (right in the app, or with BathyPicker on a PC), open them on your phone or PC, and put it on your chartplotter with AT5 Chart Maker.

## Contents

- [Highlights](#highlights)
- [Screenshots](#screenshots)
- [Install](#install)
- [How to](#how-to)
- [All features](#all-features)
- [Also available](#also-available)
- [Privacy](#privacy)
- [Credits and licence](#credits-and-licence)

## Highlights

| | |
|---|---|
| 🗺️ **Your surveys, sharp** | GeoTIFF depth surveys, even multi-gigabyte BigTIFFs, coloured by depth or slope with relief shading and contour lines, shallow water in red. The depth under the crosshair as you pan. |
| 🌊 **Free depths anywhere** | Download seabed depths for an area you draw on the chart, anywhere in the world (GMRT), or in high detail, built on the phone: Australian waters (IMAS composite with AusSeabed and state multibeam surveys), US coasts (NOAA), surveyed Canadian coasts (CHS), European seas (EMODnet), New Zealand coasts surveyed by lidar (LINZ) and Pacific island reef shallows (Digital Earth Pacific). |
| 🏝️ **3D seabed** | Rotate and fly over any depth layer. Exaggerate the height up to 100× so every reef wall stands out, drape satellite or offline maps over it, tap for depth and slope. |
| 📶 **Works offline** | Save satellite maps, tides and sea conditions for the area you fish, then use them with no signal. |
| 🌡️ **Tides and sea conditions** | Tide charts, wind, waves, swell, currents with moving flow lines, sea temperature (daily, day and night, and hourly in the Americas) and its breaks, chlorophyll, sea level and salinity. |
| 🧭 **Plan the trip** | Waypoints, routes with the least survey depth on every leg against your draft (a guide only), tracks, anchor and depth alarms, GPX in and out. |

## Screenshots

| | | |
|:---:|:---:|:---:|
| <img src="screenshots/3d-depth-100x.jpg" width="240"><br>**The seabed in 3D**<br>Exaggerate the relief up to 100× | <img src="screenshots/3d-depth-10x.jpg" width="240"><br>**Contours and depths**<br>Tap anywhere for depth and slope | <img src="screenshots/chart.jpg" width="240"><br>**Every reef in detail**<br>A 10 m survey, coloured by depth |
| <img src="screenshots/overview.jpg" width="240"><br>**Your survey on the chart**<br>Over the basemap, with the depth at the crosshair | <img src="screenshots/tides.jpg" width="240"><br>**Tides**<br>Highs, lows, sun and moon, offline | <img src="screenshots/conditions.jpg" width="240"><br>**Sea conditions**<br>Currents with flow lines, wind and waves |

### Vertical exaggeration

Hardy Reef and Heart Reef on the Great Barrier Reef, a 10 m survey made with
[BathyPicker](https://github.com/SeaBathy/BathyPicker). Exaggerate the height to make every
reef wall, channel and bommie stand out, with depth colours or satellite on top.

| 10× | 100× |
|:---:|:---:|
| <img src="screenshots/3d-depth-10x.jpg" width="240"><br>Depth colours at 10× | <img src="screenshots/3d-depth-100x.jpg" width="240"><br>Depth colours at 100× |

## Install

1. Download **[`SeaBathy-1.6.3.apk`](download/SeaBathy-1.6.3.apk)** onto your phone (or
   from the Releases page).
2. Open it. If Android asks, allow your browser or file manager to *install unknown apps*.
3. Open SeaBathy. The first start shows the whole world; zoom in to where you go.

Needs Android 8.0 or newer on an ARM phone or tablet (almost all are). Big GeoTIFFs (over about 300 MB) and BigTIFFs use the app's built-in GDAL,
which runs on 64-bit phones (almost every phone from the last several years).

## How to

<details>
<summary><b>Load your own depth survey or chart</b></summary>

1. Copy the file to the phone (a GeoTIFF `.tif` survey, or an `.mbtiles` chart pack).
2. Open the menu (☰) → **Settings** → **Load GeoTIFF** or **Load MBTiles file**.
3. Pick the file. Files from the BathyPicker app are under **This device → Download → BathyPicker**.
   A GeoTIFF is checked, then appears as a depth layer and the map flies to it.
4. In the **Layers** drawer, tap **Colours** to choose a palette and depth range. The presets
   (reef and shallows, inshore, coastal, offshore) are a quick start.

Tip: for Australian waters, [BathyPicker](https://github.com/SeaBathy/BathyPicker) makes a GeoTIFF of any
area, up to 10 m detail.
</details>

<details>
<summary><b>Get free seabed depths for anywhere</b></summary>

**Settings** → **Depths** → **Get seabed depths**, then drag a finger across the chart to draw
the area (drag the box to move it, or a corner to resize it). The depths
come from GMRT, a free worldwide model built from ship surveys. They're sharpest where ships
have surveyed and coarser elsewhere, and they're saved on the phone for offline use.

**High detail** is offered in Australian waters (IMAS and multibeam surveys; when IMAS's server
fails or refuses, Geoscience Australia's AusBathyTopo models with the AusSeabed surveys), on US coasts
(NOAA, about 3 m), on surveyed Canadian coasts and harbours (CHS), in European seas (EMODnet,
about 115 m), on New Zealand coasts surveyed by lidar since 2024 (LINZ, to about 25 m deep) and
on Pacific island reef shallows (Digital Earth Pacific, a satellite estimate to about 10 m).
The line under the box names the country and region and what it will get; GMRT fills any gaps.

To see where the sharp surveys are before drawing, tick **Detail map** in the box picker (on at
first for High detail), or turn on **Settings** → **Depths** → **Where the detail is**. Each survey
and depth model is coloured by how fine it is, from bright green (under 2 m) to slate (250 m), and
fades out as you zoom in; tap one for its name, year and detail. Overseas, dashed outlines show
where High detail looks. It's drawn from the lists in the app, so it works offline; it shows where a
survey lies, not every metre of it.
</details>

<details>
<summary><b>See the seabed in 3D</b></summary>

1. In the **Layers** drawer, tap **3D view** on a depth layer.
2. One finger rotates, two fingers pan and zoom, double-tap flies in. Tap anywhere for the
   depth and slope there; a small ball marks the spot until you tap **Clear**.
3. **View**: height (1:1 to 100×), camera presets, detail. **Map**: depth colours, satellite,
   your offline packs, your own map link or the sea conditions shown on the chart (at the time
   bar's time), with a blend slider. **Depth**: show just one
   depth band at full detail. **Contours** and **Light** do what they say.
</details>

<details>
<summary><b>Save maps for use with no signal</b></summary>

**Settings** → **Online and offline maps** → **Offline maps** → **Download** on a map, then
draw the area on the chart and set the detail with − and +. It says how many tiles that is,
and you see the size before anything is downloaded. The download runs in the background, survives patchy
signal, and the finished pack appears under your layers. **BUILT-IN** lists the satellite
maps that come with the app (Sentinel-2 cloudless, AIMS clear water and low tide, DEA low and
high tide, USGS), each with where it covers, to download without adding it as a layer first.
Saved satellite shows on land and under the depth colours.

Before a trip, **Settings** → **Online and offline maps** → **Offline test** makes SeaBathy act as
if there is no signal: what is saved (map packs, depth layers, sea conditions, tides) is outlined
on the chart, and **What's saved** lists it with what is missing at the crosshair and the boat. It
turns itself off after 12 hours.
</details>

<details>
<summary><b>Sharper satellite pictures</b></summary>

The built-in satellite map is free Sentinel-2 imagery, about 10 m per pixel: good for reefs,
sand and channels, but soft up close. In northern Australia and on the Great Barrier Reef, add
**Reefs and shallows, clear water (AIMS)** under **Online map layers**: the same 10 m pictures,
processed by AIMS to see into clear water, so reefs, sand and channels show deeper down
(**Reefs and flats at low tide (AIMS)** shows the flats and banks). Both can be saved offline. For more detail you can add any online satellite map
that gives an XYZ tile link (a web address with `{z}`, `{x}` and `{y}` in it) under
**Settings → Online and offline maps → Online map layers → Your own tile link**. Some providers have sub-metre imagery of most
coastlines. Those services are run by their owners under their own terms, which usually limit
how they may be used and whether they may be saved offline, so check before you save one. SeaBathy shows the credit you type with any map you add and can save any
of them offline: what you add and download, and keeping to each provider's terms, is up to you.
If a server refuses downloads, SeaBathy stops rather than keep asking, and suggests a service
that gives you your own key.
</details>

<details>
<summary><b>Tides</b></summary>

Tap the **Tide** chip at the top right. Choose a place, or let it follow the GPS. You get the
height now, the curve for 1, 3, 5 or 7 days, highs and lows, sunrise, sunset and the
moon, and the solunar bite times, starred when they meet sunrise, sunset or a turn of the
tide (a traditional fishing guide, not a promise). Near one of about 3,000 tide gauges
worldwide the tides are worked out on the phone from the gauge's constants (TICON-4), a year
ahead with nothing to download; near a Queensland
gauge they are Maritime Safety Queensland's official predictions; elsewhere they come from a
global tide model, and you can save weeks or months ahead for offline use. None of them is
for navigation. Tide, forecast, alert and route times are in this phone's time zone, or in UTC or
any zone you pick in **Settings** → **Tides and sea conditions** → **Time zone for times shown**.
</details>

<details>
<summary><b>Sea conditions</b></summary>

**Settings** → **Sea conditions**. Pick what to show on the map (wind, current, waves, swell,
sea temperature, temperature breaks, chlorophyll, sea level, salinity, or the temperature at a
depth you choose). Data for 200 km round your spot is downloaded and kept up to date, with a
time slider and Play: it goes back 48 hours (the forecast for the hours gone) and plays at 1x, 2x
or 4x (tap ◀ while playing), with now, each day and the satellite pictures' days marked under it;
the tide chip shows the tide at the time picked. The card says when a sea data source is down or
its picture old. Inland, the area goes over the nearest sea instead, and the box shows the
conditions there. The forecast comes first and shows within seconds (2 days unless you choose up
to 8); the satellite pictures follow, once a day. **Wind to 16 days** (off by default) adds a
coarser wind outlook, every 3 hours, from the forecast's last day to day 16 on the Wind map: a rough guide. **Sea temperature, day
and night** is NOAA's daily blend of day and night passes, for every sea. Hourly satellite sea temperature reaches only the
Americas and the eastern Pacific (the GOES satellites; no open hourly source covers Australia): there **Sea temperature (latest
hourly passes)** is offered too, fetched once an hour while it shows. Chlorophyll and water clarity come from
Copernicus Marine's daily maps with the cloud gaps filled in, NOAA's and NASA's blends as backups. The colours stop at the shore, cut along
OpenStreetMap's coastline, which is saved with the weather. The dot on the box is green when it's the
latest forecast, amber while it updates, and red when it's out of date: tap it to update.

The values box shows the readings at the boat, or at the crosshair while a layer is on: surface
temperature and chlorophyll, then the temperature at your chosen depth, then salinity and sea
level, and the tide at the time on the slider when tides are on the chart. Tap a line to show that
layer on the map, or long-press it to draw its lines over the colours instead (**On the map** →
**Over the colours**: matching lines, current, wind, wave or swell lines, temperature lines, or
nothing; a forecast's lines over a satellite map bring the time slider). Zoomed in, your waypoints, wrecks and artificial
reefs on screen each show the sea temperature, current and wind for the time on the slider (**Readings
at marks**, on by default). Open a waypoint and tap **Sea and tide here** for a graph of up to two
of wind, current, waves, sea temperature and tide there, past and forecast over 1, 3 or 7 days: drag
along it to read any hour. It reads what is saved, so it works offline. **Save the area on screen** keeps another fishing
ground, up to about 500 km across. Temperature breaks are where warm and cold water meet, often
where fish gather. **Front lines** mark the sharpest temperature and chlorophyll changes with one
line each, graded major, medium or minor by how much the water differs across it, with the
difference written on majors; they go into the chartplotter export too (**On the map** → **Front
lines**: on the satellite temperature and chlorophyll maps, on every sea map, or off).
</details>

<details>
<summary><b>Plan a route</b></summary>

Tap the route button, then move the map so the crosshair is on each point and tap to add it
(or tap waypoints). **Legs** lists each leg's bearing, distance, time, fuel and the least survey
depth against your draft plus safety margin; tap a leg, or **Profile of the whole route**, for a
seabed profile. A guide only: it can miss shallows the surveys don't show.

The measure tool gives the same for a quick line: distance and bearing, time and fuel at your
planning speed, and the least depth under it against your draft plus margin. **Profile** draws the
seabed along it, with your draft plus margin as a red line; drag along it to read any depth.

**Settings** → **Saved routes**: load, reverse, rename, export as GPX, or **Go** to navigate it.
While navigating you get distance and bearing to the next point, cross-track error and ETA, with
arrival, off-course and shallow-water alarms. Set your draft and margin in **Boat & navigation**.
</details>

<details>
<summary><b>Waypoints</b></summary>

Tap the waypoint button, move the map so the crosshair is on the spot, and tap the map. Give it a
name, icon, colour, notes and group, and change any of them later. Tap a waypoint on the chart to see or edit it, and search them all
from the Layers drawer.

**Groups and order:** above the list, **Group** shows all waypoints, one group or those in none,
and hides a group on the chart, renames it or removes it (the waypoints stay). **Sort** lists them
as added, by name, nearest first with the distance and bearing to each, or newest first. Zoomed
out, close waypoints show as one numbered circle: tap it to zoom in (Settings → Map display →
Group close waypoints when zoomed out).

**Photos:** open a waypoint and tap **Take a photo**: it's saved with the time, tide, wind, waves,
swell, current, sea temperature, sun and moon there. Forgot to drop a mark? **Waypoint from a
photo** (Layers drawer or Settings) makes one where a gallery photo was taken, from its GPS tags (or where you are, or at
the crosshair, if it has none), with the tide, sun and moon then, and the wind and sea that hour from Open-Meteo's archive.

**Catch log:** tap **Catch** under the top bar when you land a fish: it is logged at the boat (press
and hold to log it at the crosshair) with the sea temperature, current, wind, tide, moon, bite time
and charted depth there, read from what is already on the phone. Add the species, kept or released,
notes and a photo. Catches show on the chart (not in 3D yet); Settings → Boat and navigation → **Catch
log** lists them by species and shares them as GPX.
</details>

<details>
<summary><b>Man overboard</b></summary>

Tap the red **MOB** button at the top (at the foot of the side rail with the phone on its side). It marks the boat's position (or the first GPS fix, if the
GPS was off) as a waypoint, buzzes, and starts steering back to it. An aid only: steering back needs
GPS and SeaBathy open, so call for help first: VHF 16, 000 or your EPIRB.
</details>

<details>
<summary><b>Marine park zones, reef names and boat ramps</b></summary>

Turn them on in **Settings → Australia** (they cover Australian waters only). Zones cover every Australian marine park, from each authority's official zoning:
no-take in green, limited fishing in yellow, general use in blue; show all or only the no-take ones,
and tap a zone for its official name and what's allowed.
The same page adds wrecks, artificial reefs, shark gear, fishing closures, NSW seabed reefs,
seagrass beds (Seamap Australia, online only) and seabed samples (mud, sand and gravel from
Geoscience Australia, kept for offline); tap any of them for what it is.
With the GPS on, the phone buzzes and warns you when the boat goes into a no-take zone. A guide
only: the warning can be late or miss a zone, and the official zoning map is the law.
</details>

<details>
<summary><b>Good-weather alerts</b></summary>

**Sea conditions** → **Good-weather alert**: add up to three places on the map, each with how far
round it to check (2 to 50 km), and set the most wind, gusts and waves you'll go out in, how many
hours in a row, between which hours, how far ahead and on which days. Every 4 hours Android runs a
small check for a few seconds (the app itself doesn't run, so it costs next to no battery) and
tells you when a day starts or stops looking good, with a line for each day: times, wind and
direction, gusts and waves, the worst anywhere in the circle. Nothing is sent between 9 pm and 7 am.
When a day looks good it also saves that place's forecast (on any connection, Wi-Fi only, or not
at all), so tapping the alert shows it straight away, even offline. Saved forecasts are removed by
themselves 2 days after they run out.
</details>

<details>
<summary><b>Backup and restore</b></summary>

**Settings** → **Backup and restore** saves your waypoints and their photos, routes, tracks, catches and
settings in one file. Turn on the daily backup and pick a folder (Google Drive, OneDrive, an SD
card…) to keep the newest five there. A SeaBathy Desktop backup adds its waypoints and routes.

**Sync waypoints, catches and tracks** in the same panel keeps your phones and tablets in step
through that folder, with no account: each device keeps its own file in the folder's "SeaBathy
sync" folder and your cloud app moves the files. The newest change wins, deletions carry over,
and nothing goes through SeaBathy. Two phones shouldn't share a daily backup folder without sync
turned on: they would replace each other's backups.
</details>

<details>
<summary><b>Anchor alarm</b></summary>

**Settings** → **Anchor alarm** → **Drop anchor at the boat**. Set the alarm circle to your anchor
line plus a boat length. It keeps watching with the screen off, and sounds if the boat drags out
of the circle or the GPS goes quiet for a minute. **Stop anchor alarm** ends it. An aid only: it
can't sound if the phone is off or flat, or if a battery saver stops SeaBathy, so keep an anchor watch.
</details>

<details>
<summary><b>Record a track</b></summary>

**Settings** → **Tracks** → **Start recording**. It records with the screen off, shown by a
notification. **Pause** and **Resume** from the panel or the notification: the pause leaves a gap in
the line and isn't counted in the totals. **Stop and save** when you're done, then show it on the
chart or **Share GPX**. **Colour by speed** draws the line blue when slow through to red when fast,
with a key in your speed unit.
</details>

<details>
<summary><b>Swap marks with a plotter or PC (GPX)</b></summary>

**Settings** → **Import GPX, KML or KMZ** reads waypoints and routes from a chartplotter, Google
Earth, SeaBathy Desktop or another app. **Export waypoints and route** shares yours as a GPX file.
A waypoint's group goes with it (as its GPX type), and a KML folder's name becomes the group.
</details>

<details>
<summary><b>Units</b></summary>

**Settings** → **Boat & navigation**: distance, speed, depth and fuel, and separately tide
height, wind (including Beaufort), waves and swell, current and sea temperature.
</details>

## All features

<details>
<summary><b>Map layers</b></summary>

- Offline MBTiles, raster and vector, and GeoTIFF depth rasters and imagery
- Public online map layers to add in a tap, plus your own XYZ tile link
- Satellite imagery, blendable over the depths to show reef, rock and coral; AIMS pictures tuned for clear water in northern Australia and the GBR
- One layer stack with visibility, opacity, order and delete; tap a layer to go to it; a hidden layer gives its memory back
- Basemaps: dark, street map, your own, or none
</details>

<details>
<summary><b>Depth</b></summary>

- Seven palettes, your own depth range, reverse direction and relief-shading strength, all live
- Relief lit from any of eight directions, or Auto from the deep water on screen; colours that fit
  the depths on screen as you move, or a one-off fit to what is on screen
- Colour by slope instead of depth, so ledges and drop-offs stand out
- Find structure on a depth layer: pinnacles, ledges and holes marked and listed, and old river
  channels and gullies traced as lines (Off, Fewer or More), all sent to a chartplotter with the export
- Contour lines with depth labels, spaced to suit the depths on screen or as you choose, down to
  every 0.5 m (0.5 fathom, 1 foot) for fine surveys
- Make a chart from a depth layer to your own settings (Contours → Make a chart…): coloured water
  that steps exactly on the lines, the soft chart, paper chart or your own colours, a drying strip,
  a safety depth, a highlighted fishing depth, bold and fine lines, labels and soundings. It is saved
  as a layer you can hide, rename, change and share. Made on the phone from your own file; not for navigation
- Shallow water striped red below a depth you pick, on every depth layer and in 3D
- Depth under the crosshair, taken straight from a GeoTIFF or bounded from contour charts
- A quality setting (battery saver to maximum) so 1 GB+ surveys stay sharp on capable phones and light on older ones
</details>

<details>
<summary><b>3D</b></summary>

- Rotate, pan, zoom, double-tap to fly in, 45° / Low / Top / Fit and a compass
- Height from true scale (1:1) to 100×; show one depth band at the survey's full detail
- Depth or slope colours, contours with depth labels, sun, shadows, sea surface, depth profiles
- Satellite, offline packs or your own map on the terrain, sharper as you zoom in
- The sea conditions layer at the time bar's time (current, wind, waves, sea temperature...) draped over the seabed
- Waypoints in 3D, a marker where you tap, and a live boat marker with a line to the seabed and follow mode
- Detail adapts to the phone's memory, and steps down by itself if a phone struggles
</details>

<details>
<summary><b>Routes, navigation and safety</b></summary>

- Saved routes with bearing, distance, time, arrival, fuel and least depth per leg; GPX in and out
- Live navigation: DTW, BTW, XTE, SOG, COG, VMG, TTG and ETA, with arrival, off-course and shallow-water alarms (draft plus margin, tide included)
- Boat profile: cruise speed, fuel burn, tank and reserve, draft and safety margin; true or magnetic bearings; course-up; night red filter
- Anchor alarm with a swing circle, working with the screen off (an aid only, it can fail)
- Track recording with the screen off, with pause and resume; tracks shown on the chart (coloured by speed if you like) or shared as GPX
- A catch log: one tap logs a catch with the sea, tide, moon, bite time and depth then; species, kept or released, notes and a photo; on the chart, in a list and as GPX
</details>

<details>
<summary><b>Tides and sea conditions</b></summary>

- Tide curves over 1 to 7 days, highs and lows, bite times starred at sunrise, sunset or a turn of the tide, heights above the lowest tide, tide-corrected depths; about 3,000 tide gauges worldwide built in (TICON-4); modelled tides saved offline for up to two years
- Currents (with the tide's flow), waves, swell and wind, hourly for up to 8 days; optionally the wind to 16 days, every 3 hours
- Satellite sea temperature, temperature breaks, chlorophyll, sea level and salinity; temperature at a depth you choose (10 to 300 m)
- Colour layers with moving flow lines, a time slider from 48 hours back with 1x/2x/4x play, and values at the crosshair; sea temperature, current and wind shown over your waypoints, wrecks and artificial reefs
- Labelled temperature lines, graded temperature and chlorophyll front lines, a target temperature band, eddy outlines with each eddy's size and a 7-day eddy forecast (Copernicus Marine ocean model), lines where the currents meet (worked out from the same model's daily currents), and sun, moon and solunar times
- Good-weather alerts for up to three places, with wind, gust and wave limits, hours and days
- Times in this phone's time zone, UTC or any zone you choose
</details>

<details>
<summary><b>Also</b></summary>

- Free seabed depths anywhere (GMRT), and high-detail depths built on the phone for Australia (IMAS, AusSeabed), the USA (NOAA), Canada (CHS), Europe (EMODnet), New Zealand (LINZ) and the Pacific islands (Digital Earth Pacific); NASA's daily true colour picture; a latitude and longitude grid
- Offline map downloads of an area you draw, from the built-in satellite maps or your own link, with a tile count, a size estimate, background progress and retries
- Waypoints with icons, colours, notes, groups, search and sorting by name, nearest or newest, grouped into numbered circles when zoomed out; measurement tool with time, fuel, least depth and a seabed profile; positions written as DDM, DMS or DD, your choice
- A scale bar, a course arrow on the boat, and a storage screen showing what the app keeps
- A side rail when the phone is on its side, for phones mounted at the helm: the buttons run down one side (MOB at the foot) so the chart keeps its full height (Settings → Map display → Sideways layout, Rail side)
- A guided tour of the main buttons on first start (again from Settings > About), "About this layer"
  on every layer (what it shows, where from, how fresh, with its credit) and a Map key for the
  colours, lines and marks of the layers that are on
- Licences and credits screen in Settings
</details>

## Also available

- **[SeaBathy Desktop](https://github.com/SeaBathy/seabathy-desktop)**: the same app for Windows, for planning on the big screen.
- **[BathyPicker](https://github.com/SeaBathy/BathyPicker)**: draw a box anywhere in Australian waters and get a high-detail depth GeoTIFF for SeaBathy.
- **[AT5 Chart Maker](https://github.com/SeaBathy/AT5-Chart-Maker)**: turn depth contours or satellite pictures into charts for Simrad, Lowrance and B&G plotters.

Simrad, Lowrance and B&G are trademarks of their owners; SeaBathy is not affiliated with them.

## Privacy

SeaBathy has no accounts, ads or analytics, and sends nothing to this project. When you use
an online map or data service, your phone asks that service directly, so it sees your IP
address and the area or position asked about (tides and sea conditions can follow the GPS
position on their own when set to). Surveys, waypoints, catches and tracks stay on your phone,
unless you turn on the daily backup or sync, which copy them to the folder you pick (your own cloud
or SD card); nothing goes through SeaBathy. The debug log is only shared if you share it.

**Offline downloads:** the built-in offline sources are satellite maps whose licences
allow it (Sentinel-2 cloudless in small areas, AIMS, DEA and USGS). You can also download from any other map or link; that's your choice and your
responsibility under that provider's terms. Nothing is hosted or redistributed by this
project.

## Credits and licence

- **Code:** GNU GPL-3.0, see [LICENSE](LICENSE): free to use, change and share; anyone who shares a copy or a changed version must keep it free and open source under the same licence.
- **Libraries:** [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Full licence texts are in the app under Settings → About → Licences and credits.
- **Maps and data:** each map's credit is shown on screen while it's shown. Every source, its credit and its terms: [DATA_ATTRIBUTION.md](DATA_ATTRIBUTION.md).
- **Bundled data files** (in `app/src/main/assets`): not covered by the GPL; each keeps its source's licence. The OpenStreetMap-derived files (boat ramps, mooring areas, and marks from OpenStreetMap) are under the [ODbL 1.0](https://opendatacommons.org/licenses/odbl/). See "Bundled data files" in [DATA_ATTRIBUTION.md](DATA_ATTRIBUTION.md); the scripts that build them are in `tools/`.
- **Building from source, architecture and tests:** [DEVELOPMENT.md](DEVELOPMENT.md) and [BUILD_AND_TEST.md](BUILD_AND_TEST.md).
- **Changes:** [CHANGELOG.md](CHANGELOG.md). Contributions welcome: [CONTRIBUTING.md](CONTRIBUTING.md).

Screenshots use IMAS bathymetry (CC BY 4.0) of the Whitsundays and of Hardy and Heart Reefs,
downloaded in the app or made with BathyPicker. IMAS covers the seafloor only,
so in the Whitsundays shots the island heights come from GMRT (CC BY 4.0).
