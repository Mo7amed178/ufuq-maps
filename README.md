<p align="center"><img src="docs/icon.svg" width="120" alt="Ufuq Maps icon: a road and a sunrise"></p>
<h1 align="center">Ufuq Maps · أفق</h1>
<p align="center">An OpenStreetMap driving map for Android and Android Auto.<br><a href="README.ar.md">بالعربي</a></p>

Ufuq shows the speed limit, speed bumps, cameras and fuel stations on the road you are driving. The map is stored on your phone, so it works without internet.

The map covers Saudi Arabia, the United Arab Emirates, Kuwait, Qatar, Bahrain and Oman. Ufuq does not give directions yet.

## What it shows

- Your speed next to the speed limit. The gauge is blue under the limit, yellow within 10 km/h of it and red above it.
- An alert when a bump, camera, signal or stop sign is ahead on your own road. Bumps alert 300 m before you reach them, and speed cameras 600 m before. You can turn each kind off.
- On the car screen, the name of the next fuel station and its distance. It appears 10 km, 5 km and 1 km before the station.
- Traffic colours, roadworks and closed roads from TomTom. This part is optional and needs your own free key.

Street names can be Arabic or English. The map has one day look and three night looks. The phone and the car screen keep separate sizes and zoom.

## Install

You need Android 8 or newer.

### Android Auto

Install Ufuq with KingInstaller. Android Auto shows only apps that look installed from the Play Store. If you open the APK the normal way, Ufuq does not appear in your car.

1. Install [KingInstaller](https://github.com/fcaronte/KingInstaller/releases/latest). Another developer makes it.
2. Download the newest `Ufuq-0.1.N.apk` from [Releases](../../releases/latest).
3. Open KingInstaller, pick the Ufuq file and tap **Install**.
4. Open Ufuq on your phone and tap **Download map**.
5. Connect your phone to the car and open Ufuq from the app list.

Install every update the same way. Some phones need one more step, and the [KingInstaller guide](https://github.com/fcaronte/KingInstaller#readme) explains it.

### Phone only

Download the APK from [Releases](../../releases/latest) and open it. Then tap **Download map** in Ufuq.

## Map updates

Ufuq updates the map in two ways, both on Wi-Fi:

- Every 3 days it downloads a new map file of about 170 MB. You can turn this off.
- Every 6 hours it downloads the streets, bumps, cameras and stations that changed in OpenStreetMap. It starts with Saudi Arabia, and you can add the other countries in **Settings > Map updates**.

If something on the map is wrong, fix it at [openstreetmap.org](https://www.openstreetmap.org). Ufuq shows your fix after its next update.

## Live traffic

TomTom gives a free key with a monthly limit and does not ask for a credit card.

1. Make an account at [my.tomtom.com](https://my.tomtom.com).
2. Open **API & SDK Keys** and copy **My first API key**.
3. In Ufuq, open **Settings > Live traffic** and paste the key.

## Privacy

Ufuq has no account, ads or tracking. Your settings, saved cameras and TomTom key stay on your phone.

If you add a TomTom key, Ufuq asks TomTom for the traffic around the place on the map. Without a key it sends TomTom nothing.

You can export your settings to a file. The file contains your TomTom key, so do not share it.

## Build

```bash
./gradlew assembleDebug          # the app, needs JDK 17
./map/build-map.sh gcc-states    # the map file, needs Java 25 or newer
```

A [GitHub workflow](.github/workflows/map.yml) builds the map every day. [`map/drive-map.yml`](map/drive-map.yml) sets what goes into it, and [`drive_style.json`](app/src/main/res/raw/drive_style.json) sets how it looks.

## Credits and license

- The map data is © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), under the ODbL. [Geofabrik](https://www.geofabrik.de) provides the extract.
- [MapLibre](https://maplibre.org) draws the map and [Planetiler](https://github.com/onthegomap/planetiler) builds the file.
- The traffic data is © TomTom.
- The code is under the [GPL-3.0](LICENSE).

The map can be wrong. Follow the signs on the street.
