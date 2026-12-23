# SeaBathy data attribution

SeaBathy does not own any bathymetry, chart or map data, and it ships and hosts none. You
download depths in the app from the sources below, or load files of your own. Only load files
you have the right to use; don't load files made from commercial chart products or scraped map
tiles.

## Bundled data files

A few small data files are built into the app (in the source, under `app/src/main/assets`). They
are made by SeaBathy from open data. They are not covered by the app's GPL-3.0 licence; each
keeps its source's licence, credited in the sections below:

| File | Licence |
| --- | --- |
| `zones/ramps.geojson` (boat ramps) | [ODbL 1.0](https://opendatacommons.org/licenses/odbl/), © OpenStreetMap contributors |
| `navmarks/navlines.geojson` (mooring areas, anchorages, marinas) | ODbL 1.0, © OpenStreetMap contributors |
| `navmarks/navmarks.geojson` | features marked `"src":"OpenStreetMap"`: ODbL 1.0, © OpenStreetMap contributors; the rest: each state's or AMSA's CC BY licence |
| `zones/zones.geojson`, `zones/places.geojson` | CC BY (see the marine park zones section) |
| `fishing/*.geojson` | CC BY 4.0 or CC BY 3.0 AU (see the shipwrecks section) |
| `tides/msq_stations.json` | CC BY 4.0, © State of Queensland |
| `tides/ticon_gauges.bin` (tide gauges worldwide with their harmonic constants; built by `tools/ticon_index.py`) | TICON-4, CC BY 4.0 (see the tides section) |
| `bathypicker/*.json` | lists of AusSeabed surveys and models (names, links, credits), from Geoscience Australia's catalogue, CC BY 4.0. They also draw the detail map (where the sharp surveys are: the box pickers, Settings > Depths > Where the detail is), from their names, years, detail and boxes, credited while it shows: "© Commonwealth of Australia (Geoscience Australia), AusSeabed, CC BY 4.0, with IMAS marine park mosaics (Flukes & Monk 2026), CC BY 4.0" |
| `ne_land.bin` | Natural Earth, public domain |
| `placenames/placenames.bin` (names suggested for new tide spots) | [GeoNames](https://www.geonames.org/), CC BY 4.0 |
| `coastlines/australia_coast.land` (land and shore of charts made in the app) | [GEODATA COAST 100K 2004](https://pid.geoscience.gov.au/dataset/ga/61395), © Commonwealth of Australia (Geoscience Australia), CC BY 4.0; packed as AT5 Chart Maker packs it (`tools/make_land.py` there) |

The scripts that build them are in `tools/` (`tools/zones`, `tools/navmarks`,
`tools/fishing_layers`, `msq_tide_index.py`, `ticon_index.py`, `build_ne_land.py`, `build_place_names.py`).

## Online maps

The maps below are fetched straight from each provider while you look at
them; this project doesn't host or redistribute their tiles. Both apps
(Android and Windows) show each map's credit on screen while it is shown,
on the chart and in the 3D view.

| Map | Credit shown | Provider's terms on offline copies |
| --- | --- | --- |
| OpenFreeMap Dark / Liberty (basemaps; free, no account or key) | OpenFreeMap © OpenMapTiles, © OpenStreetMap contributors | Basemap only: not offered for download |
| Coastline for the sea conditions (OpenFreeMap map tiles round each saved area; built-in world outline) | OpenFreeMap © OpenMapTiles, © OpenStreetMap contributors (ODbL); Natural Earth (public domain) | Kept on the device with the sea conditions it belongs to, removed with them |
| OpenStreetMap | © OpenStreetMap contributors | The [tile usage policy](https://operations.osmfoundation.org/policies/tiles/) bans bulk downloads |
| OpenTopoMap | © OpenStreetMap contributors, SRTM, OpenTopoMap (CC-BY-SA) | Asks for no bulk downloads |
| USGS Imagery | USGS The National Map | Allowed (US public domain) |
| OpenSeaMap seamarks | © OpenSeaMap contributors | Shown online only |
| Sentinel-2 cloudless 2024 (EOX), the built-in offline source (also in 3D) | EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2024) | Free for non-commercial use under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) with its credit. EOX sells offline copies separately, so the app saves only small areas of it (at most 30,000 tiles each) for personal use, at a gentle pace |
| Coast at low tide / high tide (DEA Tidal Composites, 2024, Geoscience Australia's WMS) | DEA Tidal Composites © Commonwealth of Australia (Geoscience Australia), CC BY 4.0, doi:10.26186/150381; contains modified Copernicus Sentinel data | Allowed: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), and the service lists no fees or access constraints. Cite: Newey, V., Bishop-Taylor, R., Phillips, C., Sagar, S. (2025). Digital Earth Australia Tidal Composites. Geoscience Australia, Canberra. https://doi.org/10.26186/150381. Offshore Great Barrier Reef reefs are not in it |
| Reefs and shallows, clear water (AIMS North Australia Sentinel-2 composite, 15th percentile true colour, 2nd Ed., 2015-2024, 10 m; tiles from eAtlas's map cache) | Contains modified Copernicus Sentinel data [2015-2024] processed by AIMS (https://doi.org/10.26274/HD2Z-KM55) | Allowed: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) ([terms](https://catalogue.eatlas.org.au/geonetwork/srv/api/records/c38d2227-25c0-4d1e-adbc-bddb4aac1929)); the service lists no fees or access constraints. The record says the Sentinel credit is a requirement of the licence. Cite: Hammerton, M., & Lawrey, E. (2024). North Australia Sentinel 2 Satellite Composite Imagery - 15th percentile true colour (NESP MaC 3.17, AIMS) (2nd Ed.) [Data set]. eAtlas. https://doi.org/10.26274/HD2Z-KM55. Northern Australia and the Great Barrier Reef only. A research server, so the app saves areas of at most 30,000 tiles each, at a gentle pace |
| Reefs and flats at low tide (AIMS Tropical Australia Sentinel-2 low-tide composite, 30th percentile true colour, 1st Ed., 10 m; tiles from eAtlas's map cache) | Contains modified Copernicus Sentinel data [2015-2024] processed by AIMS (Hammerton and Lawrey, 2024) | Allowed: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) ([terms](https://catalogue.eatlas.org.au/geonetwork/srv/api/records/ec1db691-3729-4635-a01c-378263e539b6)). Cite: Hammerton, M., & Lawrey, E. (2024). Tropical Australia Sentinel 2 Satellite Composite Imagery - Low Tide - 30th percentile true colour and near infrared false colour (NESP MaC 3.17, AIMS) (1st Ed.) [Data set]. eAtlas. https://doi.org/10.26274/2bfv-e921. Tropical coast only; saved in areas of at most 30,000 tiles each, as above |
| Satellite-estimated shallow depths (Copernicus Marine, BATHYMETRY_GLO_PHY_COASTAL_L4_MY_016_001, released November 2025; map tiles from its WMTS, not the raw data) | Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/mds-00364 | Shown online only: the app doesn't save it offline. An estimate from satellite pictures, about 100 m, 0 to 40 m: not for navigation |

The apps' built-in offline download source is Sentinel-2 cloudless, saved only
in small areas (see above). From 1.6.3 the Android app's Offline maps screen
also lists the other built-in satellite maps that may be saved (AIMS clear
water and low tide, DEA low and high tide, USGS) to download straight away;
NASA's daily pictures are too coarse to be worth it and aren't listed. "Save this area offline" (also in the 3D view)
works with the online maps you add, except the ones whose providers ask for no
offline or bulk copies (OpenStreetMap, OpenTopoMap) and the online-only
Copernicus depths. For a link you add yourself, whether its terms allow
saving it is your choice.

EOX's CC BY-NC-SA 4.0 terms cover non-commercial use only: a commercial fork
of SeaBathy needs its own licence from EOX (its Commercial
Attribution-RestrictedUse licence) to show or save EOX's map.

Not built in, because of their licence, caching or key terms: NSW Imagery (the
catalogue says CC BY 4.0 but links CC BY-ND, and its caching terms are
unclear), Queensland imagery (CC BY-SA with an indemnity, and its Planet fill
may not be cached), Tasmanian imagery (CC BY-NC-ND, no draping) and LINZ
Basemaps (needs an account key). You can still add any of them as a link of
your own if its terms allow it.

Some map services need an account or licence for use in apps, so they are not
built in. You can still add a map link of your own with "Add a map link" if its
terms allow it; the app shows the credit you type with it, exactly as typed.
For a map or link you add yourself, the
offline downloader will download from whatever you choose:
**the choice is yours, and so is checking whether a provider's terms allow it**.
SeaBathy is a tool: what you download with it, and from where, is up to you. The
table above says what the listed providers' terms say. The phone's 3D view keeps
online tiles only for as long as each server's own cache headers allow.

You are responsible for following each provider's terms, including limits
on request volume, offline copies and commercial use. The same applies to
any custom tile link or download source you add yourself.

## Tides and place names

| Data | Source | Terms |
| --- | --- | --- |
| Tide heights | Open-Meteo Marine API (`sea_level_height_msl`), with E.U. Copernicus Marine Service Information. The apps fit tide harmonics to this data to work offline | CC BY 4.0; free for non-commercial use |
| Official tide predictions, Queensland (Android app) | Maritime Safety Queensland predicted high and low tides for 77 stations, from [data.qld.gov.au](https://www.data.qld.gov.au/) (one dataset a station, e.g. `shute-harbour-tide-gauge-predicted-high-low-data`). The app keeps a list of the stations, with each one's mean sea level (the mean of a year of its 10-minute predictions, same source), and downloads each year's CSV straight from data.qld.gov.au when a tide spot is near one. At the 60 stations where a curve drawn through the highs and lows is a poor fit, it also downloads that year's 10-minute predictions (about 1.8 MB) and draws the tide from them | CC BY 4.0, © State of Queensland (Department of Transport and Main Roads); credited on the tide screen while shown |
| Tide gauge predictions (worldwide, offline) | Harmonic constants of about 3,000 coastal and river tide gauges from TICON-4, built into the app (`assets/tides/ticon_gauges.bin`, built by `tools/ticon_index.py`: one record per gauge; lake gauges, duplicates, 8 records that disagree with Maritime Safety Queensland, the records of three sources whose times aren't in UTC (WSV, SFWMD, RWS) and two single records left out; short records that can't separate their constituents give way to a trusted record of the same waters within 10 km; SA and SSA left out at a few records TICON flags; constants rounded, four constituents' phases turned to the app's convention, names shortened); the app predicts the tide from them itself. Cite: Hart-Davis, M.G., Dettmering, D., Seitz, F. (2025). TICON-4: TIdal CONstants based on GESLA-4 sea-level records. SEANOE. https://doi.org/10.17882/109129; and Piccioni, G., Dettmering, D., Bosch, W., Seitz, F. (2019). TICON: TIdal CONstants based on GESLA sea-level records from globally located tide gauges. Geoscience Data Journal 6(2), 97-104. https://doi.org/10.1002/gdj3.72. TICON-4 is analysed from the GESLA-4 sea-level records (Haigh, I.D. et al. (2023). GESLA Version 3: A major update to the global higher-frequency sea-level dataset. Geoscience Data Journal 10(3), 293-314. https://doi.org/10.1002/gdj3.174; GESLA-4, https://gesla787883612.wordpress.com), which gathers the records of national agencies (among them the Bureau of Meteorology, NOAA, LINZ and the University of Hawaii Sea Level Center) | CC BY 4.0 (TICON-4). Not to be used for navigation; credited on the tide screen and the chart's credit line while shown (GaugeIndex.CREDIT): "TICON-4, Hart-Davis, Dettmering & Seitz (2025), CC BY 4.0" |
| Place search | Open-Meteo Geocoding API (GeoNames data) | CC BY 4.0 |
| Suggested name for a new tide spot | [GeoNames](https://www.geonames.org/), built into the app (`assets/placenames/placenames.bin`, built by `tools/build_place_names.py`); no network contact | CC BY 4.0; credited beside the suggested name |

Tides are modelled, not an official tide table, except near a Maritime Safety
Queensland station in the Android app, which uses its official predictions. Near
one of the built-in TICON-4 tide gauges (within 10 km, 5 km up a river), the
Android app works the tides out from that gauge's constants instead of the model;
those are predictions, not an official tide table either. The apps say which they
show.

## Sea conditions

Sea conditions are downloaded from these free services and saved on the
phone or PC only. SeaBathy shows their credit on the map while they're shown.
The Android app's sea and tide graph at a waypoint (from 1.6.3) reads only what is
saved, and shows under it the credit of the forecast actually saved ("Weather data by
Open-Meteo.com (CC BY 4.0), with E.U. Copernicus Marine Service Information", or for
the backup "NOAA GFS and WaveWatch III (via PacIOOS, University of Hawaii)") and of the
tides it draws (Maritime Safety Queensland, TICON-4 or the Open-Meteo tide model, worded
as on the tide screen).
From 1.6.3 the Android app can also drape the sea layer shown on the chart over its 3D
seabed: drawn on the phone from the same saved data (nothing more is downloaded, the shore cut
by the coastline already saved), and the 3D view's map credit is the same "Sea: ..." line the
chart shows for it.

| Data | Source | Terms |
| --- | --- | --- |
| Currents, waves, swell, sea temperature forecast | Open-Meteo Marine API, with E.U. Copernicus Marine Service Information (Météo-France SMOC and MFWAM), ECMWF, DWD and NOAA models | CC BY 4.0; free for non-commercial use. Credited on the map while shown. From 1.6.3 the Android app also keeps the 48 past hours of the same forecast (for its time bar), under the same credit |
| Wind and gusts (and the optional wind outlook to 16 days, every 3 hours) | Open-Meteo Forecast API (ECMWF, NOAA GFS and other national models) | CC BY 4.0; free for non-commercial use. The outlook is 3 variables over at most 14 days a request, so one call a point. The 48 past hours kept for the Android time bar (from 1.6.3) come in the same request, under the same credit |
| Backup forecast (wind, waves and swell), shown only when Open-Meteo can't be reached or is at its limit | NOAA GFS and NOAA WaveWatch III, via PacIOOS ERDDAP (University of Hawaii) | U.S. Government models, free and open ("may be used and redistributed for free", per the licence on PacIOOS's dataset pages: [ncep_global](https://pae-paha.pacioos.hawaii.edu/erddap/info/ncep_global/index.html), [ww3_global](https://pae-paha.pacioos.hawaii.edu/erddap/info/ww3_global/index.html)); credited on the map while shown |
| Where ships have surveyed (GMRT multibeam coverage mask, GMRT's map server `wms_merc_mask`, layer GMRTMask) | Multibeam coverage: GMRT, Global Multi-Resolution Topography (Ryan et al. 2009, doi:10.1029/2008GC002332), CC BY 4.0. Not for navigation | Shown online only: the app doesn't save it offline. [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) under GMRT's [terms of use](https://www.gmrt.org/about/terms_of_use.php), with the citation; tiles are fetched only while the layer is on screen |
| Satellite sea temperature | NASA JPL MUR SST v4.1, via NOAA CoastWatch ERDDAP; backups NOAA Coral Reef Watch CoralTemp, then NOAA Geo-polar Blended (GHRSST) | Free and open; credit the source |
| Sea temperature, day and night (from 1.6.3, a map of its own, worldwide) | NOAA Geo-polar Blended SST Analysis, Diurnal Correction (Day+Night), GHRSST, near real time, global 5 km, daily (ERDDAP dataset noaacwBLENDEDsstDLDaily on NOAA CoastWatch, PolarWatch's copy as the backup); only the area is asked for, once a day with the other satellite pictures | "GHRSST protocol describes data use as free and open" (the dataset's licence, read 2026-12-19); US Government data. Credited on the map "Sea temperature: NOAA Geo-polar Blended SST (GHRSST), via NOAA CoastWatch". [Terms](https://coastwatch.noaa.gov/erddap/info/noaacwBLENDEDsstDLDaily/index.html) |
| Sea temperature (latest hourly passes) (from 1.6.3; only for areas the GOES satellites see: the Americas and the eastern Pacific, as no open hourly source covers Australia or Asia) | GOES-West: NOAA ACSPO GOES-18 hourly SST L3C, 0.02°, NOAA/NESDIS/STAR, via NOAA CoastWatch West Coast ERDDAP (dataset goes_west, sea temperature and quality level). GOES-East: NOAA GOES-19 hourly SST, 0.02°, via NOAA CoastWatch Caribbean and Gulf of America Regional Node / Atlantic OceanWatch ERDDAP (NOAA AOML, dataset goes19SSThourly). The last 6 hours over the area (at most 120 cells a side), once an hour and only while that map shows; the newest clear value of each spot is kept | GOES-West: "GHRSST protocol describes data use as free and open"; its acknowledgement is shown on the map while saved: "These data were provided by Group for High Resolution Sea Surface Temperature (GHRSST) and the National Oceanic and Atmospheric Administration (NOAA)." ([terms](https://coastwatch.pfeg.noaa.gov/erddap/info/goes_west/index.html)). GOES-East: "The data may be used and redistributed for free but is not intended for legal use, since it may contain inaccuracies", no warranty; credited on the map "Sea temperature (hourly): NOAA GOES-19, via NOAA CoastWatch Caribbean and Gulf of America Regional Node / Atlantic OceanWatch (NOAA AOML)" ([terms](https://cwcgom.aoml.noaa.gov/erddap/info/goes19SSThourly/index.html)) |
| Satellite chlorophyll | From 1.6.3: E.U. Copernicus Marine Service, OCEANCOLOUR_GLO_BGC_L4_NRT_009_102 (the same product as water clarity), gap-free daily multi-satellite chlorophyll-a (CHL), 4 km, read from its open map tiles (WMTS) in a grey log scale; only the area is sent. Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00279. Backup, 5 days blended: NOAA-20 VIIRS daily, via NOAA CoastWatch; then Copernicus Sentinel-3A OLCI, then NASA Aqua MODIS: the first with a picture from the last 10 days | Copernicus Marine: free for any purpose under the [Copernicus Marine licence](https://marine.copernicus.eu/user-corner/service-commitments-and-licence), with the credit "Generated using E.U. Copernicus Marine Service Information" and the DOI; no warranty. NOAA: free to use and redistribute. Sentinel data must carry "Contains modified Copernicus Sentinel data". Credited on the map by the source the saved map came from |
| Sea level anomaly | NOAA CoastWatch blended altimetry (Sentinel-3, CryoSat-2, Jason, SARAL), generated using AVISO+ products | Free to use and redistribute with this credit: "Data courtesy of NOAA; Sentinel data courtesy of Copernicus Program; Generated using AVISO+ products" |
| Salinity | NOAA CoastWatch SMAP, then SMOS, daily | Free to use and redistribute |
| Water clarity (shown as a rough visibility: an estimate) | From 1.6.1: E.U. Copernicus Marine Service, OCEANCOLOUR_GLO_BGC_L4_NRT_009_102, gap-free daily multi-satellite Secchi depth (ZSD), 4 km, read from its open map tiles (WMTS) in a grey scale; only the area is sent. Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00279. Backup: NASA Ocean Biology Processing Group, Aqua MODIS Kd490, near-real-time, daily, 4 km, via NOAA CoastWatch West Coast (ERDDAP datasets erdMH1kd4901day_R2022NRT, the last 10 days blended, and erdMH1kd4908day_R2022NRT, the 8-day map, filling gaps). Until 1.5.8: NOAA's S-NPP, which ended in November 2026 | Copernicus Marine: free for any purpose under the [Copernicus Marine licence](https://marine.copernicus.eu/user-corner/service-commitments-and-licence), with the credit "Generated using E.U. Copernicus Marine Service Information" and the DOI; no warranty. NASA: [NASA open data](https://www.earthdata.nasa.gov/data-and-information-policy); credit requested. Credited on the map while shown, and in the app's licences |
| Eddy forecast (optional, off by default: where eddies move over the next 7 days) | E.U. Copernicus Marine Service, GLOBAL_ANALYSISFORECAST_PHY_001_024, daily mean sea surface height (zos), 1/12°, read from its open map tiles (WMTS) in a grey scale, about 40 tiles a day; only the area is sent. Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00016 | Free for any purpose under the [Copernicus Marine licence](https://marine.copernicus.eu/user-corner/service-commitments-and-licence), with that credit and the DOI; no warranty. A model forecast: a guide only. Credited on the map while the paths show, and in the app's licences |
| Where currents meet (optional, off by default: lines where the surface water has gathered over the last 3 days, worked out on the phone) | E.U. Copernicus Marine Service, GLOBAL_ANALYSISFORECAST_PHY_001_024, daily mean surface currents (cmems_mod_glo_phy-cur_anfc_0.083deg_P1D-m, uo and vo), 1/12°, from 3 days back to 7 days ahead, read from its open map tiles (WMTS) in a grey scale, once a day while on; only the area (a degree wider) is sent. Generated using E.U. Copernicus Marine Service Information; https://doi.org/10.48670/moi-00016. For a day without them saved, the Open-Meteo forecast's own currents (credited as above) stand in, from about when the forecast was downloaded | Free for any purpose under the [Copernicus Marine licence](https://marine.copernicus.eu/user-corner/service-commitments-and-licence), with that credit and the DOI; no warranty. Worked out from a model: a guide only. Credited on the map while the lines show, and in the app's licences |
| Temperature at depth | HYCOM Consortium (ESPC-D-V02 ocean model) | Public release; demonstration product with no guarantee of availability |
| Latest true colour | NASA Global Imagery Browse Services (GIBS), VIIRS | NASA data, no restriction on use; credit requested |
| Seabed depths | GMRT, Global Multi-Resolution Topography (Ryan et al. 2009, doi:10.1029/2008GC002332); also fills the gaps in the high-detail depths outside Australia | CC BY 4.0; not to be used for navigation |
| High-detail depths (Australia) | Flukes, E. (2026), Multi-resolution bathymetry composite surface for Australian waters (EEZ), IMAS, doi:10.25959/Y9VF-V723; AusSeabed surveys, © Commonwealth of Australia (Geoscience Australia), and the Australian Hydrographic Office's HIPP surveys and AHO Reference Surfaces, © Commonwealth of Australia (Australian Hydrographic Office), and state surveys, each credited in the _sources.txt saved beside the file | CC BY 4.0; not to be used for navigation |
| High-detail depths (Australian Marine Parks) | Flukes, E. & Monk, J. (2026), Bathymetry of the Australian Marine Parks, Institute for Marine and Antarctic Studies (IMAS), University of Tasmania (Seamap Australia, with Our Marine Parks grant funding), https://metadata.imas.utas.edu.au/geonetwork/srv/eng/catalog.search#/metadata/fb451be4-9de1-4bc2-8fd6-0f285f90916f; one mosaic per park, read in place from IMAS's public files for the parks finer than the composite | CC BY 4.0; not to be used for navigation. Credited "IMAS composite (Flukes 2026) and marine park bathymetry (Flukes & Monk 2026)" on the chart when a build uses one |
| High-detail depths (AusSeabed warehouse) | Surveys AusSeabed serves only from its data warehouse (warehouse.ausseabed.gov.au), cut for the drawn box: Sydney Harbour 2004 (Coastal CRC); Crowdy Head Offshore 2021; Port Phillip Bay tie lines 2021, drift algae 2018 and Portsea Hole 2018 (Deakin University Marine Mapping); Southern Gulf of Carpentaria (GA0276); all © Commonwealth of Australia (Geoscience Australia) | CC BY 4.0 (each checked in GA eCat); not to be used for navigation |
| High-detail depths (Australia, when IMAS's server fails or refuses, as it did from 25 November 2026; from 1.4.9) | Geoscience Australia's AusBathyTopo depth models (Australia 250 m 2026; Great Barrier Reef, Northern Australia, Torres Strait, Bass Strait and Perth 30 m) and regional compilations (North West Shelf, Rowley Shelf, south-west and south-east margins, Otway Basin, Bonaparte and Browse), © Commonwealth of Australia (Geoscience Australia), CC BY 4.0, from warehouse.ausseabed.gov.au and ausseabed-public-bathymetry.s3.ap-southeast-2.amazonaws.com; AusSeabed surveys, Geoscience Australia, the Australian Hydrographic Office (HIPP surveys and AHO Reference Surfaces, © Commonwealth of Australia (Australian Hydrographic Office)) and the other survey owners, CC BY 4.0. The list is in `app/src/main/assets/bathypicker/ausseabed.json`. |
| High-detail depths (Western Australia) | Seabed LiDAR (5 m, 2023 and 2024) and harbour soundings (1 m, from 2023), © State of Western Australia (Department of Transport), from its public WA Bathymetry Portal, CC BY 4.0, read from gis.transport.wa.gov.au. Only the part in the box is downloaded. The list is in `app/src/main/assets/bathypicker/extra_surveys.json`, made by `tools/wa_surveys/build_wa_surveys.py`. |
| Check for newer depths | The app's own survey list (the file above) from its public code page on GitHub, and the dates of IMAS's files. Nothing about the areas saved is sent. |
| High-detail depths (USA) | NOAA NCEI coastal DEMs, from NOAA's DEM global mosaic (gis.ngdc.noaa.gov), made for the drawn box; the DEMs used are named in the sources file | US public domain. Credited "Depths: NOAA NCEI coastal DEMs (public domain)" |
| High-detail depths (Canada) | Canadian Hydrographic Service NONNA-10 non-navigational bathymetry, from CHS's coverage service (nonna-geoserver.data.chs-shc.ca) | Open Government Licence - Canada; not for navigation. Credited "Contains information licensed under the Open Government Licence - Canada (CHS NONNA, not for navigation)" |
| High-detail depths (Europe) | EMODnet Bathymetry Consortium (2024), EMODnet Digital Bathymetry (DTM 2024), from EMODnet's coverage service (ows.emodnet-bathymetry.eu) | CC BY 4.0 |
| High-detail depths (New Zealand) | Toitū Te Whenua Land Information New Zealand, New Zealand Coastal LiDAR 1m DEM, read in place from LINZ's public files (nz-coastal on AWS) | CC BY 4.0 |
| High-detail depths (Pacific islands) | Digital Earth Pacific, Pacific Community (SPC), satellite-derived bathymetry from Sentinel-2 (product version 0.0.1), read in place from its public files; an estimate, shallow water only | CC BY 4.0. Credited "Depths (estimate): Digital Earth Pacific, Pacific Community (SPC), satellite-derived bathymetry, CC BY 4.0; contains modified Copernicus Sentinel data 2024 (ESA)" |

Outside Australia each high-detail build lists, in the sources file saved beside it, every source
that has depths in that file (and GMRT when it filled gaps), with the credit line above. Nothing is
hosted by SeaBathy: each phone asks these services for the area drawn.

The forecasts come from models about 8 km apart. Near the shore, round
headlands and in narrow channels the real current can be very different.

## Buoys and beacons (beta layer)

Off by default. Shown only after the user ticks that it is not for navigation. Built by
`tools/navmarks` from these free datasets (positions rounded to about 1 m, lines simplified to about 15 m, mark
types mapped to IALA region A symbols):

- Navigation aids and public moorings: Transport for NSW (CC BY); WA Department of Transport,
  Navigation Aids DOT-004 and Abrolhos Islands public moorings (CC BY 4.0); Vicmap Hydro
  navigation points (CC BY 4.0); Queensland lighthouses (State of Queensland, CC BY 4.0); AMSA
  aids to navigation (CC BY 4.0).
- Mooring areas, anchorages, marinas and some mooring buoys: © OpenStreetMap contributors,
  [ODbL](https://opendatacommons.org/licenses/odbl/) ([copyright](https://www.openstreetmap.org/copyright)).

Pipelines and submarine cables were removed in 1.5.2 until their data licences are confirmed.

Licence: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). SeaBathy simplified this data as
described above; the data owners don't endorse SeaBathy.

Many marks are missing (most Queensland marks, SA, NT and Tasmania; Victorian marks have no port or starboard type), some are out of date, and some
types are guessed from the data. Not for navigation.

## Marine park zones, reef and island names, boat ramps

Each is off until turned on (on the phone: Settings → Australia; on the desktop: the switches at the top of the side panel). Built from
these free datasets:

- Marine park zones, from each authority's own zoning (all Creative Commons Attribution, CC BY;
  built by `tools/zones/build_zones.py`):
  Australian Marine Parks zones, Department of Climate Change, Energy, the Environment and Water
  (DCCEEW); Great Barrier Reef Marine Park Zoning, Great Barrier Reef Marine Park Authority;
  Great Barrier Reef Coast, Moreton Bay and Great Sandy marine park zones, Queensland Government;
  NSW Marine Protected Areas, NSW Department of Primary Industries (Fisheries); Marine Park
  Zoning, South Australian Department for Environment and Water; Fisheries Guide fishing
  prohibition orders (closed waters and marine park sanctuary areas), WA Department of Primary
  Industries and Regional Development; Tasmanian Marine Reserves (no-take and restricted take
  zones), the LIST, © State of Tasmania (CC BY 3.0 AU); and for Victoria, the NT, other
  Tasmanian reserves and WA park outlines, the Collaborative Australian Protected Areas Database
  (CAPAD) 2024, DCCEEW. For WA marine parks with no fishing order (Barrow Island, Montebello
  Islands), the sanctuary zones are the park parts CAPAD lists as IUCN Ia. Each zone is grouped
  by its official zone name: sanctuary, marine national park, preservation, scientific research
  and restricted access zones as no-take; habitat protection, conservation park, buffer,
  recreational use and special purpose zones as limited fishing; the rest as general use.
  Island land is left out. No-take zones are simplified to about 11 m, limited zones to about
  30 m and general use to about 150 m; small zones are kept. Zones that apply only part of the
  year carry their months (`from`, `to`).
- Reef, island, shoal, bank, rock and seamount names: Composite Gazetteer of Australia,
  Geoscience Australia and the states and territories (CC BY 4.0); Great Barrier Reef Features,
  Great Barrier Reef Marine Park Authority (CC BY 4.0), including reef numbers for unnamed reefs.
  Islands and rocks are kept only in the sea or within about 3 km of the coast, tested against
  Natural Earth 1:10m land and coastline (public domain).
- Boat ramps: © OpenStreetMap contributors (ODbL), slipways not marked private.

A guide only: zones change, and the official zoning map and rules for each park are the law.
Not for navigation.

## Fishing tools

The structure finder, drift planner, chartplotter export and catch log download nothing of their own:

- Find structure works on the phone from the depth layers already loaded. Its method follows NOAA's
  Benthic Terrain Modeler (bathymetric position index at two scales, and slope; Walbridge, S., Slocum, N.,
  Pobuda, M. and Wright, D. J. (2018), Unified Geomorphological Analysis Workflows with Benthic Terrain
  Modeler, Geosciences 8(3), 94). Its marks are an automatic guess from those depths, and say so.
- Its old channel and gully lines are traced on the phone from the same depths: dips filled by
  priority-flood (Barnes, R., Lehman, C. and Mulla, D. (2014), Priority-flood: An optimal
  depression-filling and watershed-labeling algorithm for digital elevation models, Computers &
  Geosciences 62, 117-127) and water run to the steepest lower cell (D8; O'Callaghan, J. F. and
  Mark, D. M. (1984), The extraction of drainage networks from digital elevation data, Computer
  Vision, Graphics, and Image Processing 28(3), 323-344). The lines carry the credit of the depth
  layer they were traced from, and are an automatic guess.
- The drift planner uses the phone's GPS, and for its forecast estimate the sea conditions already saved
  (credited above).
- The chartplotter export writes what is on screen (waypoints, structure marks, contours traced from the
  depth layer, the sea conditions' lines, no-take zone edges) to a GPX file shared from the phone. Each
  source keeps its own terms above; the file says it is not for navigation. When it holds sea conditions
  lines, its metadata names what they were worked out from, as the chart credits it: the satellite
  pictures by who made each, "Generated using E.U. Copernicus Marine Service Information" with the DOI
  (moi-00016) for eddy forecast paths and model current lines, the ocean colour DOI (moi-00279) for
  Copernicus chlorophyll fronts, and Open-Meteo (CC BY 4.0) for lines from the forecast's currents.
- The catch log keeps, with each catch, values read from what is already on the phone: the saved sea
  conditions (Open-Meteo, CC BY 4.0, with E.U. Copernicus Marine Service Information; or NOAA via PacIOOS;
  satellite sea temperature from NASA JPL MUR SST via NOAA CoastWatch, or the backup that answered:
  NOAA Coral Reef Watch CoralTemp or NOAA Geo-polar Blended, each credited as such), the tides (Maritime Safety
  Queensland, TICON-4 or the tide model, each CC BY 4.0) and the depth layer shown (its own credit). Each
  catch shows the credits of the values it carries. Shared as GPX, the file's metadata names only the
  sources its catches use, with the licence link, says the values were picked and rounded by SeaBathy,
  and that they are not for navigation.

## Shipwrecks, artificial reefs, shark gear, fishing closures, NSW seabed reefs, seagrass, seabed samples

Each is off until turned on (Settings → Australia). The first four are built into the app by
tools/fishing_layers/build_fishing_layers.py (licences checked at each primary source on
2026-11-21); the NSW reefs are fetched from the NSW Government's own map service for the area on
the chart and kept on the phone. This project doesn't host or proxy any of them.

- Shipwrecks (about 5,700): Australian National Shipwrecks, from the Australasian Underwater
  Cultural Heritage Database, © Commonwealth of Australia (Department of Climate Change, Energy,
  the Environment and Water), CC BY 3.0 AU (data.gov.au), fetched through IMAS Seamap Australia's
  WFS; Shipwrecks (WAM-002), © Western Australian Museum, CC BY 4.0 (data.wa.gov.au); Shipwrecks,
  © Government of South Australia (Department for Environment and Water), CC BY 4.0
  (data.sa.gov.au). The WA and SA records replace the national record of the same wreck (same
  name, close enough for how rough the national position is, years agreeing); wrecks in New
  Zealand and national positions given only to the whole degree are left out. Positions are often
  approximate; the tap card warns how far out each may be and links to the wreck's own page (the national
  database's, or the WA Museum's for its wrecks) for its history.
- Artificial reefs: Artificial reef sites - Queensland, © State of Queensland (Department of the
  Environment, Tourism, Science and Innovation), CC BY 4.0; Artificial Reefs (Narrowneck), City of
  Gold Coast, CC BY 3.0 AU (data.gov.au). Port Phillip Bay's reefs (DataVic) are not included yet:
  the DataVic record didn't resolve and Victoria's open-data service timed out when this was built.
- Shark control gear: Queensland Shark Control Program equipment locations (April 2024), © State
  of Queensland, CC BY 4.0 (publications.qld.gov.au). Gear is moved and changed.
- Fishing closures and management areas: Great Barrier Reef Marine Park Special Management Areas
  (seasonal closure, restricted access, public appreciation, maritime cultural heritage and
  natural resources conservation areas; the dugong, netting and dory areas, which bind commercial
  fishers, are left out), Whitsundays and Hinchinbrook Plan of Management no-anchoring areas,
  © Great Barrier Reef Marine Park Authority, CC BY 4.0; Fish habitat areas - Queensland, © State
  of Queensland, CC BY 4.0; Fisheries Guide - Consolidated Notices and Orders (DPIRD-061), WA
  Department of Primary Industries and Regional Development, CC BY 4.0: the closed waters, wreck
  sites, species and gear rules that bind recreational fishers and that the marine park zones
  don't already show (commercial-only orders and whole-coast orders are left out). Outlines are
  simplified to between about 2 m and 150 m by size. A guide only, not the law.
- NSW seabed reefs: NSW seabed reef extent 2023 ("Reef" outlines only), © State of NSW (NSW
  Department of Climate Change, Energy, the Environment and Water), CC BY 4.0 (SEED), fetched
  from mapprod3.environment.nsw.gov.au by map tile when the layer is on and the chart is zoomed
  in over the NSW coast.
- Seagrass: Lucieer V, Walsh P, Monk J, Flukes E (2026), Seamap Australia National Benthic Habitat
  Layer (NBHL), Institute for Marine and Antarctic Studies (IMAS), University of Tasmania, CC BY 4.0
  (https://metadata.imas.utas.edu.au/geonetwork/srv/eng/catalog.search#/metadata/4739e4b0-4dba-4ec5-b658-02c09f27ab9a,
  licence re-read 2026-12-19), not to be used for navigation. Map pictures of the seagrass extent
  (layer seamap:SeamapAus_NBHL_seagrass) from IMAS's map service, geoserver.imas.utas.edu.au, from
  zoom 8, only while the layer is on (online only; the chart keeps recent pictures in its cache). A
  tap asks the same service what is under that one point (GetFeatureInfo) for the card, which names
  the survey each bed is from (its source owners are in the data). Credited on the chart while on.
- Seabed samples: Marine Sediments (MARS) database, © Commonwealth of Australia (Geoscience
  Australia), CC BY 4.0 (https://pid.geoscience.gov.au/dataset/ga/69869, licence re-read
  2026-12-19 in GA's catalogue), the Seabed Sediments Collection fetched from the AusSeabed data
  warehouse's WFS (warehouse.ausseabed.gov.au) one zoom-8 map tile at a time, when the layer is on
  and the chart is at zoom 8 or closer; each request carries only the tile's box. Records at one
  spot are merged into one sample (the top of a core first) and only samples with a Folk class or
  grain-size shares are kept, on the phone, for offline. Credited on the chart while on.

Not for navigation.

## Not for navigation

SeaBathy and the data it shows are for research, planning, educational, and situational-awareness use only.

They are not official nautical charts.

Do not use SeaBathy or the data it shows as the sole source for navigation, vessel operation, anchoring, route planning, or safety-of-life decisions.

Use official hydrographic charts, local notices to mariners, and appropriate navigation equipment.

## Bundled label font

`app/src/main/assets/glyphs/Open Sans Regular/` holds MapLibre glyph ranges for
Open Sans (SIL Open Font License 1.1; older Open Sans releases were Apache License 2.0),
used for waypoint names on the app's built-in
None and Custom basemaps so labels also render offline.

## Credits inside depth files

From 1.6.4 the depth files the Android app saves carry the credit of the data they were made from in the
TIFF Copyright tag (33432), so it stays with a copy. A depth file opened in the app that has that tag shows
its credit on the chart.

## Checking the services

Settings > Waypoints and backup > Data sources asks each service above for a small answer to see whether it is
working, only when the page is opened or Check again is pressed. No position or other detail is sent.

## Looking up server names

The app uses the phone's own DNS. Only when that can't find one of the data servers above, it asks Cloudflare's public DNS over HTTPS (`cloudflare-dns.com`) for that server's address. Only the server's name is sent. See Cloudflare's [1.1.1.1 privacy policy](https://developers.cloudflare.com/1.1.1.1/privacy/public-dns-resolver/).
