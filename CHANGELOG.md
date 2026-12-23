# Changelog

## 1.6.6 — 2026-12-23

- **Western Australia in much finer detail.** High detail now uses WA's Department of Transport's public
  surveys: 21 seabed LiDAR areas from 2023 and 2024 at 5 m (Esperance, Albany, Bremer Bay, Hopetoun,
  Augusta, Yallingup, Kalbarri, Shark Bay, Carnarvon, Coral Bay, Exmouth, Onslow and more) and 41
  harbour and channel surveys at 1 m, up to February 2026. Most of these places had only a 250 m model.
- **Western approaches to Broome** (2024, Australian Hydrographic Office) is in High detail too.
- **Newer depths for areas you saved.** About once a day, with internet, the app looks for newer surveys
  over the high-detail areas of Australia on your phone. The layer's card says what is new, and Update
  shows the size, downloads the area again and puts it in place, with your name, colours and contours
  kept. The check itself never sends the areas you saved. Turn it off in Settings > Depths > Check for
  newer depths.

## 1.6.5 — 2026-12-23

- **3D button on the chart**, under Catch: there while a depth layer is on screen. With one it opens
  straight away; with more it asks which, the one under the crosshair first.
- **Get seabed depths** is in the side panel, under Settings.
- **Shorter layer cards.** Each depth layer shows 3D and Colours; More folds out the rest: opacity,
  contours, structure, order, about, rename and remove.

## 1.6.4 — 2026-12-22

- **Marine zones, boat ramps, names and buoys show again when the app opens.** Since 1.6.2 they could
  stay off the chart if they were already on at the start, depending on the phone's speed.
- **Data sources** (Settings > Waypoints and backup): every free service the app gets its data from,
  what it is used for, its licence, and whether it is working or down right now. Checked only when you
  open the page.
- **The credit is inside the depth files.** Depths you download carry the credit of the data they are
  made of (the TIFF Copyright tag), so it stays with a copy, and opening a depth file that has one shows
  it in the corner of the chart. The 3D view credits the depths too, not only the map over them.
- **Structure** waits for a depth layer that is still opening instead of saying nothing is loaded.
- **Wind and current lines** stay evenly spread when you zoom out, with no dense patch left behind.
- **Minutes read "8 min"**, not "8m", which looked like metres.
- **Overseas high detail** still downloads when GMRT, which fills the gaps round it, sends an empty
  answer or is down: it is asked again, then the finer depths are saved without it.
- **Clearer messages** when a download server is busy or down (which one, and what to try), when a GPX
  file is damaged, and when some of its points have no usable position.
- **Depths above the water:** ground the tide never covers reads "land", not "dries".
- **Sideways and large text:** the route and measure cards take half the screen on a phone held
  sideways, large text no longer cuts off the coordinates, and every button on a layer's card fits.
- **A much shorter credit line.** One line with the short names of whose data is on screen; layers saved for
  other places no longer fill it. Tap it for every credit in full, with links to the licences. It also stays
  in sight above the route and measure cards, which used to cover it.
- Less memory used after the app is closed and opened again while it waits for a first position.
- The sharp coastline is fetched for a new place when you move the map with the sea on show.

## 1.6.3 — 2026-12-20

- **Time zone for times.** Settings > Tides and sea conditions > Time zone for times shown: this
  phone's (as before), UTC or any zone; tide, forecast, alert and route times follow it. When it
  isn't the phone's, the tide screen says which zone it is and sea conditions times carry it
  ("UTC+10"). Alerts still wait for the morning on the phone's clock. Times saved in files (GPX,
  tracks, photos) are unchanged.
- **Bite times.** The tide screen and chart show the solunar bite times as windows, starred when
  they meet sunrise, sunset or a turn of the tide. A major runs an hour either side of the moon
  overhead or underfoot, a minor half an hour either side of moonrise or moonset; the stars follow
  the tides the screen shows. Drag along the chart to see when one starts. Turn them off in Tides >
  Settings > Bite times on the tide chart.
- **Contours every 0.5 m** (or 0.5 fathom, 1 foot) in the Contours dialog, labelled 2.5 m, 3 m
  and so on, with a bold line every 2.5 m. Zoomed out over more than 30 m of water they widen to a
  line every metre. Auto is unchanged.
- **Relief light from any direction, or Auto** (from the deep water on screen), and **colours that
  fit the depths on screen** as you move. In a depth layer's Colours, Hillshade > Light from picks
  north-west (as before) or any of seven other compass points, or Auto, which lights the slopes from
  the deep side of what is on screen and turns only when the seabed does. Depth range > Colours
  fit > The depths on screen stretches the colours over the depths in view each time the chart
  comes to rest (only when an end would move more than 15% of the range, and while following the
  boat only after a real move); moving a slider, typing a depth or picking a preset sets it back to
  Fixed. Presets has a one-off Fit to the depths on screen. Worked out on the phone from the depths
  already drawn; the 3D view keeps its own Light tab.
- **Detail map.** Shows where sharp depth surveys are before you draw a High detail box (in the box
  picker, or Settings > Depths > Where the detail is). Each survey and depth model from the lists
  High detail plans with is coloured by how fine it is, from bright green (under 2 m) to slate (the
  250 m national model), fading out as you zoom in; tap one for its name, year and detail. Outside
  Australia, dashed outlines show where High detail looks for the USA, Canada, Europe, New Zealand
  and Pacific depths. Drawn from the lists in the app, so it works offline. The line under a drawn
  box still says exactly what that box gets. Online map layers has **Where ships have surveyed
  (GMRT)**, GMRT's multibeam coverage worldwide.
- **Satellite pictures tuned for clear water** (AIMS) for northern Australia and the GBR, and
  built-in pictures can be saved straight from Offline maps. Online map layers has two new ones:
  **Reefs and shallows, clear water (AIMS)**, Sentinel-2 at 10 m processed to see into the water,
  and **Reefs and flats at low tide (AIMS)**. Offline maps now lists the built-in satellite maps
  (Sentinel-2, both AIMS, DEA low and high tide, USGS) with where each covers and a Download that
  goes straight to the area picker, with no need to add them as a layer first. Saved pictures show
  on land and under the depth colours. A download that runs past the edge of a map's pictures no
  longer counts those tiles as failed.
- **Old channels and gullies**: the structure finder can trace them from your depth layer (Off by
  default), with their depths and length, and send them to the chartplotter. In the Structure list,
  Old channels and gullies: Off, Fewer or More draws them as violet lines under the numbered marks,
  wider where channels join; tap one for its depths ("12 m deepening to 25 m, 1.4 km") and whether
  it ends in a hole. An automatic guess from the chart depths, worked out on the phone; Clear
  structure, or removing the layer, takes them away.
- **Seagrass beds** (online) and **seabed samples** (mud, sand, gravel; kept for offline) in
  Settings > Australia. Seagrass shows the beds mapped in Seamap Australia's National Benthic
  Habitat Layer from zoom 8; tap one for its species, place and the survey that mapped it (online
  only). Seabed samples are Geoscience Australia's grab and core samples, coloured by their main
  part (mud brown, sand yellow, gravel grey); they load as you zoom in, are kept for offline, and a
  tap shows the class ("Gravelly sand"), the gravel, sand, mud and carbonate shares, depth, date and
  survey. Settings > Storage lists and clears the kept samples.
- **Measure shows time, fuel and least depth**, warns below your draft and margin, and draws a
  seabed profile; route legs and whole routes have the profile too. The measure card adds the time
  at your planning speed (GPS or cruise, as the route card) and the fuel at your burn rate, and the
  least depth under the line from the depth layers turned on, worded as on the route card (with the
  tide where it is added, and the share surveyed). Its bearing now follows the True or Magnetic
  setting. **Profile** draws the seabed along the line in your depth and distance units, with water
  above it, a dashed red line at your draft + margin (less the tide now where it is added) and red
  where the seabed rises above it, gaps where there is no survey, a tick where each leg ends, and
  the depth at any place as you drag along it. In **Legs**, tap a leg for its profile, or **Profile
  of the whole route**. It reads only the depths already on the phone; hidden layers aren't read.
- **Side rail when the phone is on its side** (Settings > Map display), for phones mounted at the
  helm. The top bar becomes a rail down the left or right (Rail side): menu, GPS, waypoint, route
  and measure at the top, MOB always at the foot, the coordinates in a small label beside it, so the
  chart keeps its full height. Automatic uses it on a phone on its side but not a tablet; Always
  side rail when sideways, or Top bar always. The tide chip, values box, cards and credits keep
  clear of it.
- **Waypoint groups** (list filter, hide a group on the chart, rename), **nearby waypoints grouped
  when zoomed out** (tap to zoom in), and **sort by nearest** (distance and bearing) **or newest**.
  Give a waypoint a group with the Group row when you make or edit it (a new one starts in the
  group the last one went in). Above the waypoint list, **Group** lists all, one group or those in
  none, and a group can be hidden on the chart (and in 3D and the plotter file), renamed or removed
  (its waypoints stay). **Sort** orders the list as added (as before), by name (WPT 2 before WPT
  10), nearest first with the distance and bearing on each row (from the boat, else the phone's
  last position, else the chart centre), or newest first. Zoomed out to 11 or less, close waypoints
  show as one numbered circle; tap it to zoom in. Turn that off in Settings > Map display > Group
  close waypoints when zoomed out. GPX keeps the group as each waypoint's type, and a KML folder's
  name becomes the group on import.
- **Pause a track**, from the Tracks panel or the notification; the pause leaves a gap in the line
  and is left out of the distance, moving time and top speed. While paused the GPS is off, the chip
  says "Paused" and the notification has Resume and Stop and save; the pause lasts through a
  restart. Shared as GPX, a paused track has a segment each side of the pause, and a GPX track's
  segments are kept apart when it is imported. **Tracks coloured by speed** (Tracks > Colour by
  speed): the live and saved lines run blue under 2 kn, green to 6, yellow to 12, orange to 20 and
  red above, from the speed over at least 30 s, with a key in your speed unit. A saved track stays
  dashed; one without times keeps the plain colour.
- **Catch log.** A Catch button logs a catch at the boat (long-press: the crosshair) with sea
  temperature, current, wind, tide, moon, bite time and charted depth; species, kept or released,
  notes and a photo; catches show on the chart, in a list, in backups and as GPX. Not shown in 3D yet.
  The values are read from the sea conditions, tides and depths already on the phone: nothing is
  downloaded. Settings > Boat and navigation > Catch log lists them by species and turns the button
  and the chart symbols on or off.
- **Sea and tide at a waypoint.** A waypoint's Sea and tide here button shows a graph of up to two
  of wind, current, waves, sea temperature and tide, past and forecast: solid up to now, dashed
  ahead, over 1, 3 or 7 days, with night shaded and arrows for where the wind and current go. Drag
  along it to read any time ("Fri 14:00 · wind 14 kn SE, gusts 19 · tide 1.32 m"). Read from the
  sea conditions and tides already saved, so it works offline and downloads nothing; with none
  saved there it says so, with a button to Sea conditions. The two lines chosen are kept.
- **Sea readings at your marks.** With sea conditions shown, waypoints, wrecks and artificial reefs
  on screen show sea temperature, current and wind for the time on the slider ("24.1 °C · 0.8 kn NE ·
  wind 12 kn SE"), changing as you step or play through the forecast. Zoomed in, up to 30 marks
  nearest the middle of the chart, read from the sea conditions already saved: nothing extra is
  downloaded. The satellite's sea temperature is used where saved, else the forecast's. Marks on
  land and wrecks whose position may be kilometres out get none. Turn them off in Sea conditions >
  On the map > Readings at marks.
- **Sync between your devices** without an account: waypoints, catches and tracks merge through
  your own cloud folder; the newest change wins. Settings > Waypoints and backup > Backup and
  restore > Sync waypoints, catches and tracks uses the daily backup's folder (Google Drive,
  OneDrive…): each device keeps its own file in its "SeaBathy sync" folder, with the photos and
  finished tracks it names, read when the app comes back (at most every 10 minutes) or on Sync now
  and written when you leave the app. Deletions carry over too; a record changed on two devices
  keeps the newer change and says so. The settings list how many changes aren't synced yet and the
  devices seen, each with Forget this device. Routes aren't synced. With sync on, each device's
  daily backups carry its own tag, so two phones sharing the folder no longer replace or prune each
  other's backups.
- **The time bar goes back 48 hours**, plays at 1x/2x/4x, marks days, now and satellite dates; the
  tide chip follows it; and the card names any sea data source that is down or old. Hours gone are
  marked "(hindcast)" on the card and shown darker under the slider; while playing, ◀ sets the
  speed. The tide chip reads "Tide at 14:00 ▲ 1.2 m" for a picked time; depths, route checks, the
  shallow alarm and navigation still use the tide now. A satellite that didn't answer, a picture
  over 10 days old, or water clarity from NASA's backup is named on the card, and the box's dot
  turns amber rather than red when only a satellite source is out. The past hours come in the same
  requests (no extra calls); areas saved before get them at their next update.
- **Two sea layers at once**: pick what is drawn over the colours (current, wind, wave or swell
  lines, or temperature lines); the values box shows the tide at the bar time. Sea conditions > On
  the map > Over the colours: Matching lines (as before), Current, Wind, Wave or Swell lines,
  Temperature lines (the satellite's surface temperature, over any map) or Nothing; or long-press a
  line in the values box to put it over the colours. A forecast's lines over a satellite map bring
  the time bar with them, and the card names both times ("Sea temperature, satellite 16 Dec ·
  current flow Tue 14:00"). The box outlines the line of what is over the colours and, with tides
  on the chart, adds a Tide line for the time on the bar (shown only: depths keep the tide now).
- **Wind to 16 days.** An optional wind outlook past the forecast's days, to day 16, every 3 hours,
  on the Wind map (Settings > Sea conditions > Wind to 16 days; off by default). The slider steps
  hourly through the forecast, then every 3 hours; the card says "Wind outlook: coarser, every 3
  hours (rough guide)" and the box shows the wind alone there. Wind and gusts only, on a coarser
  grid (64 points), downloaded for My spot (at most twice a day) and for an area you update by
  hand, and saved for offline use. Current, waves and swell keep the forecast's days; alerts and
  the drift planner are unchanged.
- **Sea temperature, day and night** (satellite), for every sea, Australia's included: NOAA's
  Geo-polar Blended daily map from day and night passes of many satellites, corrected for the day's
  warming, 5 km with no gaps. Comes with the daily satellite pictures; its reading shows on the
  box's Sea line while it is the map shown.
- **Hourly satellite sea temperature** for areas in the Americas and eastern Pacific (no open hourly
  source covers Australia). Show on the map > Sea temperature (latest hourly passes) appears only
  where the GOES-West or GOES-East satellites see the area: each spot's newest clear value from the
  last 6 hours, the card saying "Satellite passes to 14:00". Fetched once an hour while that map
  shows (never otherwise), and its reading joins the box's Sea line. Cloud leaves gaps, so it never
  feeds the breaks, fronts or temperature lines.
- **Chlorophyll without cloud gaps**: a daily gap-filled map from Copernicus Marine (the same
  service as water clarity), so the chlorophyll map and its front lines have no cloud holes; the
  card says "Satellite map for <day> (gaps filled)". NOAA's 5-day blend is the backup, and its card
  and credits are as before. No open service has chlorophyll by the hour.
- **Front lines.** Temperature and chlorophyll fronts drawn as single lines, graded and labelled, on
  the satellite temperature, breaks and chlorophyll maps (or every sea map), and in the chartplotter
  export. Each is one magenta line along the sharpest change, thicker for a major front (1 °C or
  more across, or twice the chlorophyll), with the difference written on majors ("1.4°", "×2.3");
  chlorophyll fronts are dashed. Worked out on the phone from the saved satellite pictures. Sea
  conditions > On the map > Front lines. Fix: temperature lines and eddies now update after a
  satellite-only update.
- **Eddy size** shown on each eddy (e.g. W +22 cm · 90 nm): the width of its widest closed outline,
  in your distance unit, on the sea level and eddies map and in the chartplotter export. Sea level is
  now fetched a degree past the area so eddies at its edge can be measured; its colours still come
  from inside the area.
- **Eddy forecast**: where eddies are expected to move over the next 7 days, from the Copernicus
  Marine ocean model (Settings > Sea conditions > Eddy forecast). Each eddy on the sea level map gets
  a thin dashed path with dots at +3 d and +7 d, also in the chartplotter export. Off by default;
  when on, the model's sea level (about 40 small map tiles) comes once a day with the satellite maps
  and is saved for offline use. A guide only: eddies can stall, split or merge.
- **Where currents meet**: lines where surface water gathers, from the Copernicus Marine model
  (Settings > Sea conditions; off by default). Worked out on the phone by following the surface
  water back 3 days through the model's daily currents (about 9 km): lime dashed lines where it has
  been drawn together, where weed, foam and bait often gather, wider for the strongest. With the
  current map or on every sea map; over a forecast map they are of the time bar's day and change
  once a day, over the others today's. The card says "currents meet: model, <day>", the lines go
  into the chartplotter export, and the model's currents (two small downloads a day, only while
  this is on) are kept for offline. For a day without them saved, the forecast's own currents stand
  in, from about when it was downloaded. A guide only.
- **Sea conditions in 3D**: the sea layer on the time bar can be draped over the 3D seabed. In the
  3D view's Map list it is named with its time ("Current speed, Tue 14:00"; a satellite map by its
  day), drawn on the phone from the sea conditions already saved, clear over land and outside the
  area, with its credit; the blend slider works as for other maps. Only the colours: lines and
  moving flow stay on the 2D chart. Nothing extra is downloaded, and it isn't offered for saving.
- **Offline test.** Settings > Online and offline maps > Offline test makes SeaBathy act as if there
  is no signal and outlines what is saved, to check downloads before a trip. A bar under the top
  bar says it is on; map packs, depth layers and charts are outlined in white, saved sea conditions
  in cyan and saved tide places (with the 50 km their tides are used over) in amber. **What's
  saved** lists them with their end dates and what is missing at the crosshair and the boat ("no
  saved map tiles above zoom 12, no sea conditions"). Nothing leaves the phone while it is on (the
  download and alert checks wait too); it ends when turned off, or by itself after 12 hours, and is
  never part of a backup.
- **Guided tour** on first start (replay in Settings > About), **About this layer** on every layer,
  and a **Map key** for the layers that are on. The tour points at each main button in turn (Skip
  ends it). About this layer says what a layer shows, where it comes from, how fresh it is and what
  to keep in mind, with its credit: ABOUT on each layer in the Layers drawer, "?" on the Settings >
  Australia rows, Where the detail is and the online map layers, and "i" on the sea conditions card.
  The Map key (beside Settings in the Layers drawer, or tap the sea conditions' colour key) shows
  what each colour, line and mark on the chart means, in the same colours the chart uses.

Tides:

- **Tide gauges built in.** About 3,000 tide gauges worldwide now come with the app, each with
  its tide constants (TICON-4, CC BY 4.0). Within 10 km of one the tides are worked out on the phone
  from that gauge, a year ahead, with nothing to download, and its lowest tide (LAT) from 19 years
  of them. (Gauges TICON lists as up a river count only within 5 km; it lists none in Australia or
  New Zealand that way.) The nearest gauge is used, even one inside an estuary or harbour when the
  spot is on the coast outside it, so the tide screen says which gauge and how far away it is. Near
  a Queensland gauge, Maritime Safety Queensland's official predictions still come first; elsewhere
  the tide model is used as before. Against official tables in Australia, New Zealand and the USA,
  highs and lows are typically within a few minutes and a few centimetres; less close where the
  tide is small or turns slowly (south-west WA, Torres Strait, the Gulf). Records whose times
  aren't in UTC, or too short to trust, are left out where a better record covers the same waters.
  A gauge's lowest tide is often 10 to 15 cm above the chart datum of a tide table, up to about
  45 cm at a few ports (Wellington, Fremantle), and at a few others up to about 5 cm below it:
  heights shown read that much lower or higher, and so do depths on a chart-datum survey (with a
  manual height on a mean-sea-level survey, the other way). A chart datum typed in Settings is used
  instead, with a gauge's tides too.
- **Modelled tides 30 minutes later.** Open-Meteo labels its sea level 30 minutes early (the model
  keeps hourly means stamped at half past, and the time is cut down to the hour), so every
  modelled high and low came 30 minutes early. Tides saved offline by older versions are put right
  as they are read; nothing needs downloading again.
- **Modelled tides from local mean sea level.** The model's sea level is from the global mean sea
  level, which round Australia sits a few centimetres to over half a metre above the local one. On
  a survey from mean sea level that much water that isn't there was added to depths; it is now
  taken off. A place whose lowest tide was worked out by an older version downloads a year of the
  model once more, by itself, to find its mean level; until then depths never read deeper than before.
- **1, 3, 5 or 7 days on the tide chart.** Buttons under the date pick how many days the chart
  shows; the arrows move by that many days, and the choice is kept. With more days, the highs and
  lows list each day with its sunrise, sunset and moon. Where the tides stop inside the chart, it
  says when.

## 1.6.2 — 2026-12-13

A full check of the app, with these fixes:

- **Water clarity shows again.** 1.6.1's Copernicus Marine picture often never arrived: the service
  can take 15 seconds or more to draw a part of its map the first time anyone asks for it, and the
  app gave up after 12. It now waits up to 45 seconds, asks for an area's parts a few at a time, and
  asks again when the service is busy for a moment. If Copernicus still can't be had, NASA's picture
  is shown, as before.
- **Safety.** A man overboard still waiting for its first fix keeps the GPS and the screen on, even
  if the phone is locked meanwhile. The anchor alarm no longer says it is on when SeaBathy has no
  location permission (it can't sound then), its window follows the alarm's reason as it changes,
  it shows over the lock screen however it starts, and it tells you if Android stops it. The man
  overboard instructions show in a message that stays, not a short toast.
- **Crashes.** Starting a track without location permission could crash the app. A track that
  Android stops in the background now says so in a notice. The 3D view's "it crashed last time"
  safety check is no longer wiped each time the app closes.
- **Your data.** Restoring a backup while a track is recording no longer deletes that track.
  Backups are written safely even if Android pauses the app halfway.
- **Right numbers.** Surveys in a map grid (MGA/UTM) now come out the right shape in 3D and in
  exports. A route that runs beyond the tide station's reach no longer gets
  its tide added (only taken off at low water), so its least depth never reads too deep. Tides
  from a short record no longer swing wildly, and the "yesterday" curve isn't shifted. 16-bit
  colour pictures no longer import nearly invisible.
- **Smoother.** Depth layers, chart caches, waypoint photos, the licences page and long waypoint
  lists no longer freeze the screen. The depth readout and shallow-water warning don't wait behind
  a large survey being read. Marine zones, place names, ramps and nav marks are only read in when
  you turn them on.
- **Battery and data.** The map no longer rebuilds on every network change, the camera position no
  longer rewrites all your waypoints every 10 seconds, the backup GPS turns off again when the main
  one comes back, tides stop retrying every 5 minutes where they can't work, and water clarity
  isn't downloaded twice. Offline downloads keep the phone awake while they run, check for space
  first, don't ask twice for tiles that don't exist, and don't flood the notification.
- **Smaller download.** The GitHub APK is about 22 MB smaller (its libraries are now compressed).
- **Android 15 and 16.** Buttons no longer sit under side bars or the camera cut-out, and the
  keyboard no longer covers the route card's speed box.
- **Copernicus credit** shows only when the water clarity picture really is Copernicus Marine's.

## 1.6.1 — 2026-12-12

- **Water clarity everywhere again, cloud or not.** Since NOAA's satellite ended in November it came
  from NASA's Aqua alone, and cloud left the map empty for a week at a time. It now comes from the
  E.U. Copernicus Marine Service's gap-free daily picture: several satellites merged, with the cloud
  gaps filled in, giving the visibility (Secchi depth) for every bit of sea, as before. NASA's Aqua
  stays as the backup, blended over ten days with its 8-day picture filling the holes. An area that
  found nothing is asked again straight after the update.

## 1.6.0 — 2026-12-11

- **Water clarity up to date straight after the update.** 1.5.9 fetched it from NASA's Aqua, but an
  area that already held the old 19 November picture kept it until the day's round of satellite
  pictures, up to 20 hours later. Now a saved satellite picture more than 10 days old is fetched again
  within the hour. If its source still has nothing newer, it waits for the next day's round, not the
  next hour.

## 1.5.9 — 2026-12-10

- **Water clarity works again.** The satellite it came from, NOAA's S-NPP, ended in November 2026, and
  the map had stayed at 19 November since. It now comes from NASA's Aqua.
- **Up-to-date chlorophyll.** Its first source had stalled at 20 November. A satellite picture more than
  10 days old is now passed over for a newer one from another satellite, when there is one.
- **Charts: land where it really is when zoomed in.** On tiles from about zoom 15 the land's edge could
  stray from the shoreline near the edges of a tile, and a piece of shoreline could be missing.
- **Charts, smaller:** no slivers of depth numbers along tile edges, and where two shallow and two deep
  corners meet, the contour lines join the right pair.
- Credits: NASA Ocean Biology added; Western Australia's navigation aids are now CC BY 4.0.

## 1.5.8 — 2026-12-08

The same app, looking and working the same, doing much less to get there: a cooler phone and a
longer battery with the sea maps, 3D, charts and depth layers.

- **Sea maps' moving lines.** The wind and current lines are drawn in one go rather than as some
  6,600 separate lines 15 times a second: about a fifth of the work for the same look. With
  none of the area's water on screen they stop until the map moves.
- **3D.** The sun's shadows are worked out once when the view is still and then read in one look
  per pixel instead of 17, with the same look. The glide after a swipe ends once it can no longer
  be seen (about half the frames). Auto-rotate draws 30 frames a second and turns at the same
  speed on every screen.
- **Charts and depth layers.** A chart's tiles are kept on the phone, so panning back or opening
  the app again shows them without drawing them again. Depth tiles drawn before come straight
  from the phone without waiting behind new ones, and no longer fill the map's download cache.
  Contour lines carry only the points that can be seen.
- **GPS.** One location source, Android's fused location, instead of three (the phone's GPS and
  network are asked too only if it falls silent), so no Wi-Fi scans every few seconds. Lying
  still, the boat isn't redrawn for the GPS wandering a few metres; following, the chart moves
  once the boat has visibly left the middle. Alarms, man overboard and navigation still get
  every position.
- Smaller: the sea conditions box keeps up a few times a second while the map moves, its
  preview picture is saved on leaving the app, and the chart under the 3D view no longer
  follows the boat until the 3D view closes.

## 1.5.7 — 2026-12-08

- **Charts in the depth file's full detail.** A chart is now drawn tile by tile straight from its depth
  file as you look at it: zoomed in, every depth in the survey; zoomed out, about one per screen
  pixel. Before, a chart of a whole layer was traced from the layer's small preview, and finer
  lines waited until zoomed in close, so 0.5 m lines showed as 5 m ones.
- **Your line spacing, readable at every zoom.** Lines are only left out where they'd lie closer
  than about 6 dp: on a steep bank zoomed out the bold lines stay (every other one if even they
  crowd), and the rest come back as you zoom in. No more black charts from lines packed solid.
- **Crisp land and shore from Geoscience Australia's coastline** (GEODATA COAST 100K, CC BY 4.0),
  as AT5 Chart Maker draws them, instead of the depth file's blocky land: water is coloured up
  to the shore, and lines stop at it. Lakes and dams are noticed and use the depth file's own
  shore, as do charts outside Australia; **Shore from the depth file** turns it off.
- **Making a chart is instant**, and a chart keeps drawing with its depth layer hidden. Depths on
  the lines and spot soundings are part of the chart picture; no "0" soundings at the water's edge.
- **Cooler phone.** A chart is now pictures the map simply shows, rather than a huge file it laid
  out again at every zoom. The map draws at most 30 frames a second, and the moving lines of the
  sea maps run at 15.
- **Share** makes a GeoJSON copy of a chart when asked (simplified for a big survey). Charts made
  with 1.5.6 move over by themselves.

## 1.5.6 — 2026-12-08

- **Make a chart from a depth layer.** Contours → **Make a chart…** draws a chart of the layer's
  depths to your own settings, as AT5 Chart Maker's depth charts do: the soft chart style (pale
  yellow land, a green drying strip, blue getting lighter at every line, white deep water), paper
  chart colours, a dusk version, soft blue or your own; lines every metre (wider in deep water), any
  spacing or your own list of depths; bold lines, with the ones between appearing as you zoom in;
  line depths, and water outside them left clear if you like; a safety depth (shallower water red
  with a bold line), a highlighted depth range, depths along the lines and spot soundings. The colours
  change exactly on the lines. Light smoothing never makes water look deeper than the file says, and
  shallow patches are never left out. The chart is a layer of its own: hide it, change its opacity,
  rename it, make it again with other settings, share it as GeoJSON or remove it. It is made on the
  phone from your own depth file (no shading, and no plotter files: the app has its own 2D colours
  and 3D view, and AT5 Chart Maker makes the plotter files). Not for navigation.
- **Long panels keep their buttons on screen.** A panel taller than the screen (Settings, for one)
  scrolls inside, so its Close and other buttons no longer drop off the bottom.

## 1.5.5 — 2026-12-07

- **Wrecks, artificial reefs and shark gear stay on the chart.** Their icons are always drawn, as
  waypoints are, so they no longer come and go as you zoom (a place name, ramp or another wreck
  used to hide them), and they sit on top: above the zones, names, nav marks, tracks and your own
  layers, under only the route, the boat and waypoints.
- **Changing the basemap keeps them.** The app now reads these layers itself and hands them to each
  new basemap, so switching (say from None to your own satellite map) can't leave them empty.

## 1.5.4 — 2026-12-07

- **Wreck cards are short, with a History button.** Tapping a wreck shows its name, when it was
  lost, a one-line warning (the depth over it isn't known, how far out its position may be, and
  not to disturb it) and a **History** button that opens the wreck's own page in the national
  shipwreck database, or the WA Museum's for its wrecks. 5,613 of the 5,668 wrecks have a page.
- South Australia's corrected positions for 27 wrecks.

## 1.5.3 — 2026-12-07

- **The anchor alarm asks about battery savers.** Turning the alarm on offers the battery setting
  if SeaBathy isn't set to Unrestricted, since some phones stop apps overnight and the alarm then
  can't sound. It's asked after the full-screen question, once each time the alarm is turned on.
- **Clearer wording on what SeaBathy can't promise.** The anchor alarm, no-take zone warning, man
  overboard, shallow water checks, route tide window and fuel figure now say they are aids or
  estimates that can be wrong or fail.
- **Safety and terms** match the website: alarms can fail, fishing rules change, many wrecks are
  protected by the Underwater Cultural Heritage Act 2018, forecasts can be wrong and tides are
  modelled, and the Australian Consumer Law still applies. **Full terms** now opens the web page.
  Everyone is asked to agree once more.
- General use zones now say fishing may be allowed under the park's rules, and the plotter export
  points to the official zoning map and charts.
- **Man overboard marks only from a fresh, accurate fix** (30 seconds old or newer, within 50 m).
  A rough fix is marked as approximate and moved to the first good one; if the GPS goes off while
  it waits, it says so instead of marking nothing.
- **Anchor alarm:** sounds when the boat is clearly outside the circle even on rough fixes, warns
  after a minute of only rough fixes, never counts the same fix twice, always sounds and vibrates
  whatever the route alarm settings, and "Drop anchor at the boat" waits for a good fix.
- **Manual tide** on a mean-sea-level survey with an unknown datum no longer adds about 3 m of
  water that isn't there: nothing is added, and the tide chip says so.
- **Shoals are kept.** Shrinking a survey keeps its shallowest value instead of averaging reef tops
  away, the reef preset starts at 0 m, contour packs read "near X contour", and the app warns when
  the depth range hides shallow water.
- **Marine zones rebuilt:** Rottnest, Tasmanian reserves (from the LIST), Barrow and Montebello and
  small no-take areas corrected; seasonal closures apply only in season; zone cards give the data
  date and say when a permit is needed.
- **Suggested names for new tide spots** come from a built-in list of towns, bays, reefs and
  islands (GeoNames), with no online lookup.
- **Backups:** a cancelled or failed restore changes nothing, damaged backups are cleaned, photo
  names are checked, and backups no longer carry a live anchor alarm.
- **Credits and licences:** Open-Meteo, AHO, Copernicus and 3D map credits shown in full; licence
  texts added for ICU, libtiff, libgeotiff, libjpeg, json-c, zlib and ThreeTen; the debug log
  export says what it contains.
- Many smaller fixes: AusSeabed fallback when IMAS times out, daylight-saving days, crossing the
  180° line, GeoTIFF placement and no-data values, failed downloads and track saves reported, and
  the battery button opens SeaBathy's own settings.

## 1.5.2 — 2026-12-02

- **The anchor alarm asks to wake the screen.** On Android 14 and later, turning the anchor alarm on
  asks you to allow full-screen notifications if they are off, so the alarm can show over the lock
  screen. Without them the alarm still sounds and shows as a notification.
- **EOX's satellite map is saved in smaller areas:** at most 30,000 tiles a saved area. EOX's map is
  free for non-commercial use, and EOX sells offline copies separately.
- **Pipelines and submarine cables are gone** from the buoys and beacons layer until their data
  licences are confirmed.
- **Credits:** the licences and credits page links each data licence, notes the changes SeaBathy
  makes to bundled data, and adds the EPSG, Material Design icons, libiconv 1.17 and NOTICE texts.
  The nav marks credit now reads "© OpenStreetMap contributors".

## 1.5.1 — 2026-12-01

- **Offline downloads work with "All files access" off.** The GitHub build saved offline maps to
  `SeaBathy/OfflineDownloads` whenever it could ask for that access, even when it was off; if the
  folder was left from an earlier install, the download then failed with "Cannot open database".
  With the access off, maps now go to `Download/SeaBathy`, which needs no permission.
- **The online basemap tries again by itself.** If it fails to load while the phone is online (for
  example a moment after start-up, before the phone can look up the map server), the app tries
  again after 2, 6 and 20 seconds instead of staying on the blank offline map.

## 1.5.0 — 2026-12-01

- **Your own map links are kept.** A link added under Layers → Basemap → Custom is saved with a name
  you give it (or its server's name) and listed at the top of that panel under "Your saved maps".
  Use one again with one tap, or delete it (it asks first). Saving the same link again changes its
  name and credit. A link added by an older version is moved into the list. Backups carry the list.
- Choosing "Custom" while one of your own maps is in use opens the panel again, so you can switch
  straight to another saved map.

## 1.4.9 — 2026-11-25

- **High detail in Australia works again.** IMAS (University of Tasmania) closed its depth files and
  map layers to everyone on 25 November 2026, so High detail failed with "HTTP 403". The app still
  asks IMAS first, and when IMAS refuses it puts the same depths together on the phone from the
  sources IMAS made its composite from, all published by Geoscience Australia's AusSeabed:
  Geoscience Australia's national 250 m model underneath, its 30 m regional models (Great Barrier
  Reef, Northern Australia, Torres Strait, Bass Strait, Perth, North West Shelf) and regional
  compilations over it, and the AusSeabed surveys on top, finest last, at 10 m like IMAS. Some
  places get more than IMAS had: Shark Bay, for one, now has its 2017 10 m survey.
- The box line says when the depths will come from AusSeabed, and the credits name Geoscience
  Australia and AusSeabed.

## 1.4.8 — 2026-11-24

From testers' suggestions in the Google Play closed test:

- **Share SeaBathy** in Settings → About: Android's own share sheet with a short line and the link
  (the Google Play listing in the Play build, seabathy.com in this one). Nothing else is sent; no
  extra library or permission.
- **Rate SeaBathy on Google Play** (the Play build only), next to Share: opens the Play Store on
  SeaBathy's page. The app never asks on its own.
- **Help and guide** in Settings → About: the SeaBathy guide on seabathy.com.

## 1.4.7 — 2026-11-24

- **A shorter credit line on the chart.** The credits show in full when they change (the map first
  shows, a layer is turned on), then after five seconds, or as soon as the chart is moved, shrink
  to one short line: "Not for navigation", the map's OpenStreetMap credit, and the sources whose
  terms ask to be seen where their data shows (EOX's satellite map, Open-Meteo, Copernicus), then
  "+N more ⓘ". Tapping it lists every credit, as before. This follows OpenStreetMap's attribution
  guidelines and each provider's terms.

## 1.4.6 — 2026-11-23

- **The box line names the map that shows.** While one of the Sea or Water line's maps is on the
  chart, its line in the sea conditions box shows only that map's reading, e.g. "Visibility about
  16 m (estimate) 2 of 3" or "Chlorophyll 0.41 mg/m³ 2 of 2", so the line and the card at the bottom
  say the same thing. With the map off, the line shows all its readings again.

## 1.4.5 — 2026-11-23

- **Water clarity from the Water line.** In the sea conditions box the Water line now steps through
  its maps like the Sea line: sea level, then water clarity (the estimated visibility), then
  salinity, then off. The line showing a map says which it is ("1 of 3"), so it's clear another tap
  shows the next; the Sea line says "1 of 2" for sea temperature and chlorophyll.
- **Clear structure marks from the chart.** While structure marks are on the chart, a small
  "Clear structure" button sits at the top left, so they can be cleared without opening the list.
- **A light map to start with.** New installs open on the OpenStreetMap map (OpenFreeMap's light
  style), easier to read at first than the dark one. A map already chosen is kept.

## 1.4.4 — 2026-11-23

- **Tide added to depths again out to 50 km near Queensland gauges.** Since 1.4.2, with official
  Maritime Safety Queensland tides in use, the depth under the boat, the shallow-water alarm and a
  route's least depth only had the tide added within about 15 km of the gauge (8 km up rivers);
  further out they had no tide at all, so at a low tide they read deeper than the water was. The
  tide is now added out to 50 km, as before 1.4.2, and when the boat goes past every gauge with no
  connection the gauge's tides stay until the model's can be had.
- **Tide window:** enough water now, with the saved tides ending straight after, no longer shows
  "Not enough water".
- **Official tides:** a year whose file couldn't be saved is downloaded again rather than counted as
  saved; less memory kept after passing many gauges; Refresh says when an update is already running,
  and no longer says a download failed when nothing needed downloading.
- **Chartplotter export:** says when the contours were left out because the depth layer couldn't be
  read just then.
- **NSW seabed reefs:** reach the edges of a tablet's screen.

## 1.4.3 — 2026-11-22

- **Bigger 3D button.** On a depth layer, 3D VIEW now has the full-width row; STRUCTURE sits beside
  COLOURS and CONTOURS.
- **Tap a structure mark.** Once the structure list is closed, tapping a numbered mark on the chart
  shows what it is (pinnacle, ledge or hole, its depths and position) with Save waypoint, or the
  whole list again. A saved mark's waypoint can then be tapped to change it.
- **Chlorophyll from the Sea line.** In the sea conditions box, tapping the Sea line shows sea
  temperature, tapping it again shows chlorophyll, and once more hides it.

## 1.4.2 — 2026-11-22

Sharper Australian depths, official Queensland tides, fishing layers and fishing tools, all free.

- **Sharper depths in the marine parks.** High detail now uses IMAS's new depth mosaics of the
  Commonwealth marine parks (data to November 2026), as fine as 1 to 2 m (Solitary Islands,
  Freycinet, Beagle and others), and seven more AusSeabed surveys fetched for the drawn area only
  (Sydney Harbour 2 m, Crowdy Head, Port Phillip Bay, Portsea Hole, the southern Gulf of
  Carpentaria). Deep-water park mosaics fill only where IMAS is coarser.
- **Official Queensland tides.** Near any of 77 Maritime Safety Queensland tide gauges, tides are
  the official predictions, saved offline to the end of next year; in the north and along the reef
  coast they are drawn from MSQ's 10-minute predictions. Elsewhere the tide model is used as before.
- **Tide window for a route.** The route's legs show when your draft and safety margin clear each
  leg's shallowest charted point today and tomorrow, and whether you'd have enough water leaving
  now.
- **Fishing layers (Settings → Australia).** About 5,700 shipwrecks; artificial reefs; Queensland
  shark nets and drumlines; fishing closures, no-anchoring and fish habitat areas (Queensland, WA and
  the Great Barrier Reef); and NSW's mapped seabed reef, loaded as you zoom in and kept offline.
- **Find structure.** On a depth layer, marks pinnacles, ledges and holes from the chart depths,
  ranked, with a tap to go there or save a waypoint.
- **Drift planner.** A short test drift measures how the boat drifts and shows where to start so the
  drift carries you over a mark; or estimate it from the forecast.
- **Export for a chartplotter.** Waypoints, structure marks, depth contours, temperature lines and
  no-take edges on screen as one GPX file for a plotter's SD card.
- **Water clarity.** A satellite estimate of how far you can see in the water, in Sea conditions.
- **New map layers.** The Australian coast at low and high tide (Geoscience Australia, 10 m), and
  satellite-estimated shallow depths along coasts worldwide (Copernicus Marine, online only).
- A satellite map new in an update now comes with the next update of the area.

## 1.4.1 — 2026-11-21

Clearer sea conditions, and good-weather alerts that download far less.

- **Satellite maps say what they are.** Sea temperature, its breaks, chlorophyll, sea level and
  salinity are satellite pictures of a day already past, so while one shows there's no time
  slider and no forecast lines over it. The card says which day it is of (a whole-day average
  for sea temperature, the 5 days to that day for chlorophyll), and the box's sea temperature
  shows its date.
- **Sun and moon.** The box's sun and moon lines start with a small sun and the moon as it looks
  tonight, with fewer words.
- **Alerts download far less.** Saving the forecast for a good day no longer downloads it again
  at every check: it saves enough days to reach the good day, counts any fresh copy round the
  place, and renews it at most once a day. Tapping the notification opens the copy that reaches
  the good day.
- **Alerts in your units.** Notifications and **Check now** use your wind and wave units, the
  limits are whole forces in Beaufort, and every point checked is inside the circle you drew.
- **Within the free limit.** All the app's forecast calls together stay under Open-Meteo's free
  daily limit, the readings for older photos included.
- **Backup wind said.** When only the usual wind couldn't be had, the backup's (no gusts) is
  marked as such and the usual wind is tried again soon.
- **Smaller fixes.** Picking the layer that's already on keeps it on. The box no longer reads
  the crosshair where there's no sea data. Arrows show when zoomed in. Sea level labels use your
  units. The box's dot shows "Updating" only for the area being downloaded and turns red exactly
  when the app would update it. The settings show how far apart the forecast's points really are
  and why a download is waiting.

## 1.4.0 — 2026-11-21

High-detail depths outside Australia.

- **High detail in more places.** Besides Australian waters, **Get seabed depths** → **High
  detail** now builds a sharp depth layer on US coasts, Hawaii and the US islands (NOAA's
  coastal DEMs, about 3 m), on surveyed Canadian coasts and harbours (CHS NONNA, 10 m), in
  European seas (EMODnet, about 115 m), on New Zealand coasts surveyed by lidar since 2024
  (LINZ, 1 m, to about 25 m deep) and on the reef shallows of the Pacific islands (Digital Earth
  Pacific, a satellite estimate at 10 m, to about 10 m deep). GMRT fills whatever they don't
  cover, so the sea has no holes.
- **Says where and what.** The "Which depths?" card lists where High detail works. After you
  draw the box, the line under it names the country and region (say "USA (Florida)" or
  "New Zealand (Northland)"), what the box will get and how big the file will be, or says
  there's no high detail there and leaves **Get depths** off.
- **Credits for each source.** The layer's credit line and the sources file saved beside it
  list every source that has depths in that file, and GMRT when it filled gaps.
- The credit line under the chart names each source once, even when two layers share it.
- Nothing is hosted by SeaBathy and no depths come with the app: the phone asks each service
  for the area you draw. Not for navigation; each source keeps its own vertical datum.

## 1.3.9 — 2026-11-21

More to see on the chart and in 3D, and a download about half the size.

- **Slope colours.** A depth layer can be coloured by how steep the seabed is instead of by
  depth: ledges, walls and drop-offs stand out whatever their depth. **Colours** → **Colour by**.
- **Contour lines.** Lines of equal depth on any depth layer, with the depth written on them.
  **Contours** on the layer's row: Auto picks a spacing to suit the depths on screen, or choose
  one.
- **Shallow water in red.** Pick a depth under **Boat & navigation** and water shallower than
  that is striped red, with a solid red edge so even a small bommie shows, on every depth
  layer, in 2D and in 3D. A guide only: it takes no account
  of the tide.
- **3D: a marker where you tap.** A tap on the seabed leaves a small ball there, and the depth
  and position stay up while you turn the view. **Clear** removes it.
- **3D: a clearer boat.** The boat's marker keeps one size on the screen, with a line down to
  the seabed under it.
- **Scale bar** on the chart, in your distance unit (it can be turned off under Map display).
- **Course arrow** on the boat's dot while the boat is moving.
- **Position format:** degrees and minutes, degrees minutes and seconds, or decimal degrees,
  wherever the app writes a position. **Settings** → **Map display**.
- **Waypoints:** change a waypoint's colour or symbol after it's made. A photo with no location
  in it can go where the phone is now, as well as at the crosshair.
- **Offline maps by a drawn box.** Draw the area on the chart and set the detail with − and +;
  the app says how many tiles that is before anything is downloaded.
- **Storage:** what the app keeps on the phone and how big each part is. **Settings** → **Waypoints
  and backup**.
- **A hidden layer gives its memory back,** and a layer left hidden isn't loaded at start.
- **Tap the credit line** at the bottom of the chart to read every map and data credit in full.
- **Map credits:** a map link you add shows the credit you type and nothing more. The built-in
  satellite picture carries its owner's current credit.
- **A smaller download:** the APK is about 49 MB, down from 89 MB. It no longer carries the
  parts only Intel devices and emulators use; phones and tablets (ARM) are unaffected.

## 1.3.8 — 2026-11-19

Sea conditions, all of it:

- **Wind near the coast reads true.** Within 20 km of shore it read 3 to 4 knots light: the
  forecast service answers a point near the coast from the land unless asked for the sea, and
  the wind was blended from points 44 km apart. It's now asked for over the water, on the same
  points as the waves.
- **New wind forecasts arrive on time.** The app watched another copy of the wind model for
  new runs, and got each one about six hours late.
- **Only what has changed is downloaded.** The weather centres bring out a new wind forecast
  every 6 hours, waves every 12 and currents once a day. The app asks first (free) whether
  anything newer is out; when only the wind is, only the wind is fetched. "Update now" with
  nothing newer out keeps what's saved and says so.
- **It can't use up the free forecast service by itself.** Every request is counted and paced
  against the service's limits, tides included. Fixed: a download that repeated every few
  minutes with a 1-day forecast, or with the phone's clock set back.
- **A backup forecast** (NOAA GFS wind and WaveWatch III waves) fills in when the main service
  is down or at its limit, and the box says it's the backup. When only the sea forecast is out,
  the usual wind, gusts and all, is kept.
- **A sharp shore at every zoom.** The colours, flow lines and arrows stop at OpenStreetMap's
  coastline. Harbours, bays and estuaries are coloured; lakes and dams aren't. A picture now
  takes about a tenth of a second to draw.
- **The box on land reads the nearest water by the coastline:** "At the boat" at a ramp or a
  jetty, and the right distance from a town on a river mouth (it could say 18 or 32 km).
- **Far inland,** with no sea within 260 km, nothing is downloaded and the box says so.
- **"How the forecast works":** a short plain explanation in the Sea conditions sheet, under
  "Update now".
- Satellite pictures: more sources are tried when a server is down or slow, and their values
  reach the shore.
- The forecast runs up to 12 hours beyond the days set.
- Fixed: the box's line could be cut off after the map jumped to a new GPS position.

## 1.3.7 — 2026-11-19

- **Google Play version: offline maps download again.** That version can't be given "All files
  access", so saving to `SeaBathy/OfflineDownloads` failed every time with "Download failed". It
  now saves to `Download/SeaBathy` (Android 11 and later) or the app's own folder (Android 8
  to 10); neither needs a permission, and a file manager can open both.
- The GitHub version is unchanged: it still saves to `SeaBathy/OfflineDownloads`.
- With notifications off, the "downloading" message names the folder the map is saved in.

## 1.3.6 — 2026-11-18

- **Sea conditions rebuilt under the hood** (the screens are the same): one engine now decides
  what to download and when, one download at a time, so it can't get stuck or forget:
  - It downloads when nothing is saved, the boat has moved 100 km, the forecast runs out within
    12 hours, a newer forecast is out, or it's 6 hours old. Hundreds of kilometres offshore it
    follows the boat the same way.
  - A failed download is tried again after 30 s, 1, 2, 5, 10, then every 15 minutes, and at once
    when the internet comes back or you tap update. Never more than 6 automatic downloads an hour.
  - Whatever is saved stays on show while anything downloads; the box says when it's waiting for
    the internet instead of showing nothing.
- **The box shows the boat's weather when the map is over land** (after loading a TIFF, say),
  instead of "No sea data here". On land, it's the nearest sea, told by OpenStreetMap's coastline
  rather than the satellite sea temperature (whose servers are often down).
- **The weather is there from the start:** with no remembered position, the app asks Android once
  where it is, without turning the GPS button on.
- **The first download shows on the map as soon as the forecast is in,** not after the satellite
  pictures.
- **Changing the depth of the temperature down below** no longer marks the whole forecast as new.

## 1.3.5 — 2026-11-18

- **Sea conditions show on the map straight away:** the first time they download, the map layer
  turns on by itself (wind), so it's clear it worked. After that it stays as you leave it.
- **On land, the nearest sea:** with the boat on land (on the trailer, at home), the values box
  shows the conditions at the nearest sea in the downloaded area, and how far away it is,
  instead of "No sea data here".

## 1.3.4 — 2026-11-18

- **The boat is where you are:** a rough position from phone masts (it can be kilometres out)
  no longer replaces a GPS fix, and is only shown while there's nothing better. When it is
  shown, the circle round the boat is as big as the position is uncertain, the chart zooms out
  to fit it, and the app says it's approximate until the GPS has a fix.
- **Sea conditions when the phone's DNS misbehaves:** if the phone can't look up one of the data
  servers' names (some DNS filters, VPNs and mobile networks answer for some servers and not
  others), the app looks it up with Cloudflare's public DNS over HTTPS instead, so the satellite
  pictures and tides still download.

## 1.3.3 — 2026-11-18

- **The boat shows straight away:** turning the GPS on puts the boat on the chart at once from the
  phone's newest recent position, and uses Android's fused location (GPS, Wi-Fi and phone masts) for
  a quick first fix indoors or under a roof. It says when Location is off in Android, or when it's
  still waiting for a position, instead of showing nothing.
- **No more long "downloading":** a connection that has gone quiet is given up on in seconds, and
  the sea conditions box says when it couldn't download (no internet) and will try again.

## 1.3.2 — 2026-11-18

- **Sea conditions stop at the shore:** wind, waves and the rest are cut along OpenStreetMap's
  coastline (the one the chart draws) instead of in blocks over the land, sharp even zoomed right
  in. The coastline for an area is saved with its weather, so it works offline, and is removed
  with it. Until it's saved a built-in world outline is used. Your other layers show on land as before.

## 1.3.1 — 2026-11-18

- **Faster sea conditions:** the forecast downloads several parts at once and shows as soon as it's
  in, usually within a few seconds; the satellite pictures follow. They only change once a day, so
  they're only downloaded once a day, and a satellite server that's down is skipped quickly instead
  of holding everything up for minutes.
- **2 days of forecast by default** (up to 8 if you choose), about a third of the download.
- **Inland:** the area round your spot goes over the nearest sea instead of being mostly land, and
  the box shows the conditions at the nearest sea and how far away it is.
- **Up to date at a glance:** a dot on the sea conditions box, green for the latest forecast, amber
  while it updates, red when it's out of date. Tap it to update.

## 1.3.0 — 2026-11-18

- **Polite offline downloads:** saving a map keeps a steady pace (about 20 tiles a second), pauses
  whenever the map's server asks it to slow down, and stops if the server keeps refusing, instead
  of retrying. It then suggests a map service that gives you your own key.
- **Better good-weather alerts:** add up to three places on the map, each with a radius; the worst
  wind and waves anywhere in it count. Limits for gusts and the hours of the day as well as wind and
  waves. A notification when a day starts or stops looking good, with a line for each day (times,
  wind and direction, gusts, waves), never between 9 pm and 7 am. When a day looks good the place's
  forecast is saved too (any connection, Wi-Fi only, or off), so tapping the alert shows it straight
  away. Checks every 4 hours, only with a connection and not on low battery.
- **Draw the depths area:** getting seabed depths (High detail or Standard) now starts with an
  empty chart: drag a finger to draw the box, then drag it to move it or a corner to resize it.
  Before, the box filled the screen, so it wasn't clear you could draw one.
- **Clearer wording:** the save screens say plainly that you're responsible for having the right
  to save a map offline.

## 1.2.9 — 2026-11-17

- **Tides anywhere, even inland:** following you more than about 25 km from the sea used to give
  "No tides here". It now finds the nearest coast with tides (up to about 260 km away) and shows
  how far away that tide point is.
- **Sea conditions keep up with the boat:** leave the downloaded area and the new one downloads
  straight away when you're online, instead of waiting up to 15 minutes.
- **Smoother sea maps:** the moving wind and current lines work out the flow once per time and
  layer instead of every frame, and hold still while a panel is open, so the settings no longer
  stutter.

## 1.2.8 — 2026-11-17

- **Settings in categories:** a short menu (Map display, Depths, Online and offline maps, Boat and
  navigation, Tides and sea conditions, Australia, Waypoints and backup, About) instead of one long
  list. Each opens its own page.
- **Australia page:** marine park zones, the no-take warning, reef and island names, boat ramps and
  buoys now live together under Settings → Australia, since they cover Australian waters only and
  the rest of the app works worldwide. The zone, name and ramp buttons in the layers panel are gone.

## 1.2.7 — 2026-11-17

- **Offline saving follows each map's rules:** OpenStreetMap's own tile server and OpenTopoMap
  don't allow saving areas for offline use, and block apps that do, so SeaBathy no longer offers
  it for those two. Every other map can still be saved.

## 1.2.6 — 2026-11-17

- **Rename layers:** a RENAME button on every layer in the layers panel, so a download like
  "High detail 27.30S 153.30E (0.97°)" can be called "Moreton Bay banks". Only the name in the
  app changes; the file itself is left as it is.
- **Tidier layers panel:** the BOTTOM button is gone; the arrows move a layer up or down, and
  dim when it is already at the top or bottom (and are hidden with only one layer).

## 1.2.5 — 2026-11-16

- **Draw the box for high-detail depths:** drag on the chart to draw the area you want (two
  fingers still move the map), and see its size and the download before anything starts.
- **Download size follows the phone:** Auto picks a size this phone can build from its free
  memory, or choose 100 MB to 1 GB under Settings → High-detail download size. A bigger box
  gets slightly coarser detail instead of failing.
- **Smoother after a build:** high-detail files now open piece by piece, so they don't fill the
  phone's memory, and the map stays where you drew the box instead of jumping.

## 1.2.4 — 2026-11-16

- **One agreement instead of notices everywhere:** on first launch you agree once that SeaBathy is
  not for navigation (also under Settings → Safety and terms, and at seabathy.com/terms). "Not for
  navigation" now always leads the credits line on the chart, and the repeated notices and extra
  tick boxes on the buoys layer and zones are gone. Route guidance shows a one-line reminder when it starts, and man overboard says to call for help (VHF 16, 000, EPIRB).
- **High-detail depths for Australian waters:** "Get seabed depths for this area" now offers
  High detail as well as Standard. It builds the area on the phone from the IMAS composite with
  AusSeabed and state multibeam surveys on top, down to a metre or two where surveyed, and opens
  it as a layer, up to about 110 km across. Cancel stops it cleanly, and the list of surveys used
  is kept with the layer. This is BathyPicker's engine, now inside SeaBathy, so one app does both.
- **No-take warning** now names the zone as well as the park (for example Ningaloo Marine Park ·
  Bundegi Sanctuary Area).
- **Marine park zones rebuilt** from each authority's own zoning (Australian Marine Parks,
  GBRMPA, Queensland, NSW, SA and WA fishing orders) and grouped by the official zone name, not a
  rough category. Habitat protection and conservation park zones now show as limited fishing,
  WA's general use and recreation areas are no longer marked no-take, island land no longer
  shows as zones, and tapping a zone shows its official name and who publishes it.
- **Reef and island names:** names now read properly (McDonald, Le Geographe's), repeats close
  together are gone, and Antarctic and garbled names are left out.
- **Pipelines, cables and mooring areas** in the buoys layer: 20 tiny areas had been simplified to
  fewer than 4 corners, which could stop the map reading the whole file. They're repaired.
- **Sturdier saved settings:** a good-weather alert or photo record missing a field (say, from an
  older or hand-edited backup) now falls back to defaults instead of failing.
- **Screen readers:** the values box lines, the basemap picker and the drawer's backdrop now say
  what they are.

## 1.2.3 — 2026-11-16

- **Cleaner cards:** zone, ramp, name and mark details, the no-take warning and the other notices now use the app's own dark cards, with a coloured badge and clear rows, instead of Android's grey pop-ups.

## 1.2.2 — 2026-11-16

- **Waypoint from a photo:** pick a photo from the gallery and a waypoint is made where it was
  taken (from its GPS tags), with the photo and the tide, sun and moon then, and the wind, waves
  and swell that hour from Open-Meteo's archived forecasts. For when you took a photo but forgot
  to drop a mark. A photo with no location can go at the crosshair instead.
- **Save any online map offline:** "Save this area offline" now works with every online map;
  what you save, and keeping to each provider's terms, is up to you.
- **Licence:** SeaBathy is now under the GNU GPL-3.0: free to use, change and share, and any
  shared copy or changed version must stay free and open source.
- **Marine park zones** for every Australian marine park, Commonwealth and state: no-take zones in
  green, limited fishing in yellow, general use in blue. Show all zones or only the no-take ones,
  tap a zone for its park and what's allowed, and get a warning (with a buzz) when the boat goes
  into a no-take zone, even with the zones hidden. A guide only: the official zoning map is the law.
- **Reef and island names**: named reefs, islands, shoals, banks and rocks around Australia, and
  Great Barrier Reef reef numbers close in.
- **Boat ramps** from OpenStreetMap.
- Quick switches for zones, names and ramps at the top of the layers panel.
- **Man overboard button** at the top of the chart: one tap marks the boat's position (or the
  first GPS fix, if the GPS was off) as a waypoint and starts steering back to it, with a buzz.
- **Backup and restore** (Settings → Backup and restore): one file with your waypoints and their
  photos, routes, tracks and settings. A daily backup can go to any folder you pick, including a
  cloud drive such as Google Drive or OneDrive, keeping the newest five. A SeaBathy Desktop backup
  adds its waypoints and routes to the phone's.
- **Waypoint photos:** open a waypoint and tap Take a photo. Each photo is saved with the time,
  tide, wind, waves, swell, current, sea temperature, sun and moon at that mark.
- **Good-weather alerts** (Sea conditions → Alerts): set the most wind and waves you'll go out in,
  how many hours in a row, how many days ahead and which days (any, weekends or chosen days). A
  few times a day the app checks the forecast at your spot and tells you about each good day once.
- **Import KML and KMZ** (Google Earth) as well as GPX: points become waypoints, lines routes.

## 1.2.1 — 2026-11-16

- **Temperature lines:** smooth, labelled lines over the sea temperature maps (satellite, breaks
  and at depth), every 0.25, 0.5, 1 or 2 degrees or spaced automatically, with whole degrees drawn
  heavier. Tiny rings from satellite noise are left out. Turn them off in Sea conditions.
- **Target temperature band:** set a range, say 24 to 26 °C, and water in it shows bright with bold
  edges while the rest is dimmed, on the map and in the colour key.
- **Eddy outlines:** the sea level map now draws lines at 10, 20 and 30 cm above (solid) and below
  (dashed) average, and marks warm (W) and cold (C) eddy middles with their height. Shown on every
  sea map, they are drawn in white over the other colours, as IMOS OceanCurrent does.
- **Sun, moon and solunar times** in the values box: sunrise, sunset, first light, moon phase, and
  solunar major and minor times (a traditional fishing guide, not a promise). Worked out on the
  phone, nothing downloaded.
- **Clearer labels:** "Surface temp", "Sea temp 10 m down", and sea level as "3 cm below average"
  (satellite height against its long-term average: higher often means a warm eddy, lower a cold one).
  "Saved areas" are now "Downloaded areas", "Round my spot" is "My spot", and the satellite switch
  is "Satellite sea maps" and lists what it downloads.

## 1.2.0 — 2026-11-15

- **Buoys, beacons, pipelines (beta):** a new map layer in Settings → Map display, off by default.
  It shows channel markers, cardinals, special marks, lights, moorings, offshore pipelines,
  submarine cables and mooring areas from free government data and OpenStreetMap, with chart-style
  icons; tap a mark for its type and source. It is not for navigation: every time it is turned on,
  the app shows a warning that must be ticked first, and it starts off each time the app opens.
- **Metric by default:** sea temperature in °C and tides and waves in metres until you choose
  otherwise, wherever the phone is set to. Temperature at depth now starts at 10 m instead of 50 m.

## 1.1.2 — 2026-11-12

Small improvements to sea conditions. Everything else works as before.

- **Temperature at depth updates straight away:** choosing a new "How far down" now downloads just that
  layer for the area on the map, instead of waiting for the next full update.
- **Clearer values box:** "Surface 24.1 °C · chlorophyll 0.20 mg/m³", then "50 m down 22.0 °C", then
  salinity and sea level, so surface and deeper readings can't be mixed up.
- **Clearer names:** "Temperature at depth (model)" and "Sea level and eddies (satellite)", and a one-line
  explanation of temperature breaks (where warm and cold water meet, often where fish gather).

## 1.1.0 — 2026-11-10

Ready for Google Play. Everything you use works as before.

- **Android 16:** the app now targets Android 16 (API 36), as Google Play requires. Back now
  closes the 3D view, the waypoint sheet and the side panel first, with Android's predictive
  back animation.
- **No storage permission:** SeaBathy no longer asks for "All files access". Pick a survey
  with the file picker as before. Big surveys (over 300 MB) and BigTIFFs, of any size, are
  read straight from where they are, never copied. Smaller ones are copied once into the app,
  where they also work offline; removing the layer removes the copy.
- **Built-in maps:** the Esri satellite, ocean and topographic maps are no longer built in,
  because Esri's terms need an ArcGIS licence for use in apps. The built-in satellite map is
  now Sentinel-2 cloudless (10 m, can be saved offline). You can still add any map you're
  allowed to use, Esri included, with "Add a map link"; the app adds Esri's credit for you.
- **Privacy policy** in Settings, also at https://seabathy.com/privacy.
- **Licences:** the third-party components inside the MapLibre map engine are now listed in
  Licences and credits.
- **Downloads:** a background download that reaches Android 15's daily time limit now stops
  cleanly with a notice instead of being killed.
- **Google Play build:** a separate `play` build (`com.seabathy.app`); the GitHub APK keeps
  its id so it updates over earlier installs.

## 1.0.1 — 2026-11-09

Maintenance update. Everything works as before.

- **3D view:** rebuilt with the latest esbuild (0.28); `npm audit` reports no known vulnerabilities in the 3D viewer's build.
- **3D view:** a new **Sentinel-2 satellite** map that can be saved offline with "Save this area offline". Esri satellite stays in the list to look at, but can no longer be saved offline, because Esri's terms don't allow offline copies.

## 1.0.0 — 2026-11-09

First public release.

- **Your own surveys:** GeoTIFF depth rasters, including multi-gigabyte BigTIFFs,
  coloured with adjustable palettes and relief shading, with the depth under the
  crosshair. MBTiles charts, raster and vector.
- **Free seabed depths** for the area on screen, anywhere in the world (GMRT).
- **3D seabed view** of any depth layer, with satellite or offline maps draped on it,
  contours, profiles, shadows and a Detail setting that adapts to the phone's memory.
- **Offline maps:** download the area on screen for use with no signal.
- **Tides and sea conditions:** tide charts, wind, waves, swell, current, sea
  temperature, chlorophyll, sea level and salinity, saved for offline use, in the
  units you choose.
- **Waypoints, routes and tracks,** with GPX import and export, route depth checks
  against your draft, anchor and depth alarms.
- **No account, ads or analytics.**

Not for navigation.
