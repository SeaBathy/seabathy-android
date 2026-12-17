# Third-party software

SeaBathy's own code is under the GNU GPL-3.0 in [`LICENSE`](LICENSE). The app
is built with, and ships, the open-source software below under its own
licences. Their full licence texts ship inside the app (Settings > Licences and
credits; in the source, `app/src/main/assets/licenses.txt`). Map and data
services are listed separately in [`DATA_ATTRIBUTION.md`](DATA_ATTRIBUTION.md).

## Libraries

| Component | Version | Licence | Source |
| --- | --- | --- | --- |
| MapLibre Native for Android | 13.6.1 | BSD 2-Clause; the map engine also contains Boost, RapidJSON, earcut, protozero, HarfBuzz, FreeType and about 25 more components ([LICENSES.core.md](https://github.com/maplibre/maplibre-native/blob/main/LICENSES.core.md)), plus ICU 61 (Unicode License) and SQLite (public domain) from its Android build, each listed with its licence in Licences and credits | https://github.com/maplibre/maplibre-native |
| MapLibre Java (GeoJSON, Turf) | 6.0.1 | MIT | https://github.com/maplibre/maplibre-java |
| MapLibre Gestures | 0.0.4 | BSD 2-Clause | https://github.com/maplibre/maplibre-gestures-android |
| Timber | 5.0.1 | Apache 2.0 | https://github.com/JakeWharton/timber |
| AndroidX (core, appcompat, constraintlayout, lifecycle, work) | see `app/build.gradle.kts` | Apache 2.0 | https://developer.android.com/jetpack/androidx |
| Material Components for Android | 1.11.0 | Apache 2.0 | https://github.com/material-components/material-components-android |
| Kotlin standard library, kotlinx.coroutines | 2.2.10, 1.10.2 | Apache 2.0; `kotlin.time` contains ThreeTen backport code, BSD 3-Clause (© Stephen Colebourne & Michael Nascimento Santos) | https://github.com/Kotlin/kotlinx.coroutines |
| Gson | 2.10.1 | Apache 2.0 | https://github.com/google/gson |
| OkHttp (with its DNS-over-HTTPS module), Okio | 4.12.0, 3.6.0 | Apache 2.0 | https://github.com/square/okhttp |
| NanoHTTPD | 2.3.1 | BSD 3-Clause | https://github.com/NanoHttpd/nanohttpd |
| NGA TIFF (mil.nga:tiff) | 3.0.0 | MIT | https://github.com/ngageoint/tiff-java |
| three.js (3D view, in `terrain3d-web`) | 0.170.0 | MIT | https://github.com/mrdoob/three.js |
| Open Sans glyphs (`assets/glyphs`) | — | Apache 2.0 (older releases), SIL OFL 1.1 (current) | https://github.com/googlefonts/opensans |
| PROJ database (`assets/proj/proj.db`) | — | MIT | https://proj.org |
| Natural Earth 1:10m land (`assets/ne_land.bin`, the built-in coastline for the sea conditions) | 5.1 | Public domain | https://www.naturalearthdata.com |
| TICON-4 tide gauge constants (`assets/tides/ticon_gauges.bin`, built by `tools/ticon_index.py`), data: Hart-Davis, Dettmering & Seitz (2025), with TICON by Piccioni et al. (2019, doi:10.1002/gdj3.72). The tide engine that uses them (`AstroTide.kt`) is SeaBathy's own code, written from published formulas (Meeus; Schureman), not ported from other software | 4 | CC BY 4.0 (data) | https://doi.org/10.17882/109129 |
| LeakCanary (debug builds only, not in release APKs) | 2.14 | Apache 2.0 | https://github.com/square/leakcanary |
| High-detail depths engine (`app/src/main/java/com/seabathy/bathypicker/core`), from [BathyPicker](https://github.com/SeaBathy/BathyPicker) by the same authors | — | GPL-3.0 | this repository |
| Code in that engine that follows GDAL 3.13.3: `Proximity.java` (from `gdalproximity.cpp`) and the resampling and scale steps in `Builder.java` (from `gdalwarpkernel.cpp` and `gdalwarpoperation.cpp`) | 3.13.3 | MIT (© Frank Warmerdam, Even Rouault); full text in `app/src/main/assets/licenses.txt` | https://github.com/OSGeo/gdal |
| The LERC 2 decoder in that engine (`Lerc2.java`, for the New Zealand lidar files), ported from the decode path of Esri's LERC (`LercDecode.js`, as in the C++ `src/LercLib`) | 3.0.0 | Apache 2.0 (© 2015-2021 Esri) | https://github.com/Esri/lerc |

### Native GDAL (`app/libs/gdal-3.7.0.aar`)

Built with [GDAL4Android](https://github.com/kikitte/GDAL4Android) (commit `efebe20`,
its 16 KB page-size build, `docker/Dockerfile_16kb` with Android NDK r28). It holds these
shared libraries, each loaded as a separate `.so`:

| Library | Licence | Source |
| --- | --- | --- |
| GDAL 3.7.0 (`libgdal`, `libgdalalljni`) | MIT/X | https://github.com/OSGeo/gdal |
| PROJ (`libproj`) | MIT | https://github.com/OSGeo/PROJ |
| SQLite (`libsqlite3`) | Public domain | https://sqlite.org |
| Expat (`libexpat`) | MIT | https://github.com/libexpat/libexpat |
| GNU libiconv (`libiconv`, `libcharset`) | LGPL 2.1 or later | https://www.gnu.org/software/libiconv/ |

`libgdal` also contains GDAL's internal copies of libtiff (libtiff licence), libgeotiff (MIT/X and
Niles Ritter's notice), IJG libjpeg 6b (IJG licence: this software is based in part on the work of
the Independent JPEG Group), json-c (MIT), zlib (zlib licence) and LERC (Apache 2.0, in GDAL's
own licence text). Their notices are in Licences and credits.

GNU libiconv is under the GNU Lesser General Public License 2.1. SeaBathy uses
it unmodified, as a separate shared library that can be replaced with another
build. Its full source is at the link above, and the build scripts that produced
these binaries are in the GDAL4Android repository.
