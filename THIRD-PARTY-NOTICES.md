# Third-party notices

offtrack bundles or depends on the open-source components below. Each is
governed by its own license, reproduced or linked here as required. The
offtrack application code itself is proprietary (see LICENSE).

## Android app dependencies
| Component | Version | License |
|---|---|---|
| AndroidX Core KTX (`androidx.core:core-ktx`) | 1.13.1 | Apache License 2.0 — © The Android Open Source Project |
| AndroidX Biometric (`androidx.biometric:biometric`) | 1.1.0 | Apache License 2.0 — © The Android Open Source Project |
| AndroidX Fragment KTX (`androidx.fragment:fragment-ktx`) | 1.6.2 | Apache License 2.0 — © The Android Open Source Project |
| Kotlin standard library | (Kotlin Gradle plugin) | Apache License 2.0 — © JetBrains s.r.o. and contributors |
| Google Play services — Location (`com.google.android.gms:play-services-location`) | 21.3.0 | Android Software Development Kit License (Google). Free to include in apps; not open source. |

A full copy of the Apache License 2.0 is available at
https://www.apache.org/licenses/LICENSE-2.0 . Apache 2.0 requires that
this NOTICE be retained in distributions.

## Web viewer (viewer/index.html)
| Component | Version | License |
|---|---|---|
| Leaflet | 1.9.4 | BSD 2-Clause — © 2010–2024 Volodymyr Agafonkin, © 2010–2011 CloudMade |
| Map tiles / data | — | Map data © OpenStreetMap contributors, under the Open Database License (ODbL). |

### Map tiles — commercial use
The default tile server (`tile.openstreetmap.org`) is **not licensed for
commercial or heavy use** (see https://operations.osmfoundation.org/policies/tiles/).
Before launching commercially, set your own tile provider via the
`TILE_URL` option in the viewer (MapTiler, Mapbox, Thunderforest, or a
self-hosted server) and keep the required attribution. OpenStreetMap data
itself remains free under ODbL with attribution.
