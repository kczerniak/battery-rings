<p align="center">
  <img src="docs/icon.svg" width="112" alt="Ikona Battery Rings">
</p>

<h1 align="center">Battery Rings</h1>

<p align="center"><a href="README.md">English</a> · <b>Polski</b></p>

<p align="center">
  Widget na Androida, który pokazuje baterię zegarka z Wear OS (np. Galaxy Watch) i słuchawek
  Galaxy Buds (osobno lewa, prawa i etui), ale tylko wtedy, gdy są połączone z telefonem.
</p>

---

## Pobieranie

Gotowe pliki APK (telefon + zegarek) są w [Releases](../../releases/latest).
Instrukcja instalacji krok po kroku, także na zegarek: [docs/INSTALACJA.md](docs/INSTALACJA.md).

Apka jest po polsku i po angielsku, a język dobiera według telefonu. Można go też wybrać osobno w **Ustawienia → Aplikacje → Battery Rings → Język**.

## Co pokazuje

<p align="center">
  <img src="docs/widget-light.png" width="200" alt="Widget w jasnym motywie">
  &nbsp;&nbsp;
  <img src="docs/widget-dark.png" width="200" alt="Widget w ciemnym motywie">
</p>

Wygląd jest wzorowany na systemowym widgecie baterii Pixela. Każde urządzenie to pierścień poziomu z ikoną w środku i procentem pod spodem.

- **Zegarek**: poziom baterii, a przy ładowaniu ⚡ na pierścieniu. Piorunek pojawia się w ciągu sekundy po położeniu zegarka na ładowarce.
- **Słuchawki**: osobno lewa (L), prawa (P) i etui, każda z własnym ⚡. Odczyt idzie na żywo z prywatnego protokołu Samsunga. Jeśli kanał jest niedostępny, widget pokazuje jedną wartość, którą zna Android.
- **Etui poza zasięgiem**: przygaszony pierścień z ostatnim znanym odczytem, `~45%`.
- **Tylko połączone urządzenia**: rozłączone znikają z widgetu, a pozostałe kółka się powiększają. Gdy nic nie jest połączone, widget to mówi.
- **Układ dopasowany do rozmiaru**: siatka 2×2, jeden rząd albo kolumna, zależnie od tego, co daje największe kółka.
- Kolory biorą się z tapety (Material You), w jasnym i ciemnym motywie. Dotknięcie widgetu wymusza odświeżenie.
- **Tryby z zegarkiem** (opcjonalnie): zegarek idzie za Porą snu, Kinem z kalendarza i trybem Nie przeszkadzać na telefonie, i odwrotnie. Konfiguracja w [docs/INSTALACJA.md](docs/INSTALACJA.md#3-tryby-z-zegarkiem-opcjonalnie).
- **Budzik na zegarku** (opcjonalnie): gdy w telefonie dzwoni budzik, zegarek dzwoni razem z nim, a wyłączysz go albo uśpisz z zegarka. Działa z każdą apką zegara. Konfiguracja w [docs/INSTALACJA.md](docs/INSTALACJA.md#4-budzik-na-zegarku-opcjonalnie).
- **Aktualizacje**: apka raz dziennie sprawdza wydania w tym repo i sama instaluje nowe wersje, na telefonie i na zegarku. Konfiguracja w [docs/INSTALACJA.md](docs/INSTALACJA.md#5-aktualizacje).

## Jak to działa

Projekt ma dwa moduły z tym samym `applicationId`, czego wymaga Wearable Data Layer.

| Moduł | Rola |
|---|---|
| `app` | Apka na telefon: widget (Jetpack Glance), odczyt Buds, odbiór baterii zegarka, ekran ustawień z dziennikiem |
| `wear` | Apka na zegarek bez interfejsu: publikuje baterię przez Data Layer |

**Galaxy Buds** ([`BudsProtocol.kt`](app/src/main/java/cloud/kanvos/battwidget/BudsProtocol.kt), [`BudsService.kt`](app/src/main/java/cloud/kanvos/battwidget/BudsService.kt))

- Gdy słuchawki się łączą (`ACL_CONNECTED`), startuje usługa typu `connectedDevice`. Otwiera ona kanał RFCOMM do usługi SPP Samsunga (`2e73a4ad-332d-41fc-90e2-16bef06523f2`).
- Słuchawki same wysyłają `EXTENDED_STATUS_UPDATED` (0x61) po połączeniu i `STATUS_UPDATED` (0x60) przy zmianach. W tych ramkach są poziomy L, P i etui oraz flagi ładowania.
- Zapis do pamięci i odświeżenie widgetu następują tylko przy faktycznej zmianie wartości.
- Po rozłączeniu usługa się wyłącza. Powiadomienie usługi ma minimalny priorytet.
- Zapasowo apka czyta systemowy poziom baterii (HFP) przez ukryte API `getBatteryLevel()` i broadcast `BATTERY_LEVEL_CHANGED`.
- Wyłączona optymalizacja baterii (przycisk „Pozwól działać w tle”) pozwala Androidowi uruchomić usługę z tła, bez otwierania apki. Powiązanie przez Companion Device Manager też to daje, ale jego okno wyszukiwania nie widzi już sparowanych słuchawek.
- Słuchawki poza etui wysyłają dla etui 0 („nieznane”). Apka pamięta wtedy ostatni prawdziwy odczyt i pokazuje go przygaszony jako `~45%`.

**Galaxy Watch** ([`Reporter.kt`](wear/src/main/java/cloud/kanvos/battwidget/Reporter.kt), [`WatchLink.kt`](app/src/main/java/cloud/kanvos/battwidget/WatchLink.kt))

- Zegarek publikuje DataItem `/battery` (poziom, ładowanie, czas) co 15 minut oraz na żądanie telefonu. Telefon prosi o odczyt po połączeniu, przy dotknięciu widgetu i co 15 minut.
- Zadanie z warunkiem „ładuje się” startuje w chwili podłączenia ładowarki. W trakcie ładowania wysyła rosnący %. Przy odłączeniu system je przerywa, a apka wysyła stan bez ładowania. Zegarek trzyma się wybudzony tylko na ładowarce.

**Budzik na zegarku** ([`Alarms.kt`](app/src/main/java/cloud/kanvos/battwidget/Alarms.kt), [`AlarmRing.kt`](wear/src/main/java/cloud/kanvos/battwidget/AlarmRing.kt))

- Słuchacz powiadomień na telefonie rozpoznaje dzwoniący budzik z dowolnej apki zegara: powiadomienie z kategorią `alarm` i intentem pełnoekranowym. Wysyła wtedy do zegarka wiadomość Data Layer `/alarm/ring`, a gdy powiadomienie zniknie, `/alarm/stop`.
- Zegarek wibruje jako budzik (przechodzi przez Nie przeszkadzać) i otwiera z tła własny ekran budzika, do czego potrzebuje zgody „wyświetlanie nad innymi”. Alarm Samsunga na zegarku się do tego nie nadaje: inne apki mogą tylko zaplanować w nim budzik co do minuty, nie uruchomić go ani usunąć.
- **Wyłącz** albo **Drzemka** na zegarku wraca jako `/alarm/action`, a telefon naciska odpowiedni przycisk w powiadomieniu budzika. Apki zegara nie oznaczają przycisków, więc apka dopasowuje je po nazwie, a w razie czego po zwykłej kolejności.
- Budziki z rutyną (np. budzik Pory snu) wyłączają się ekranem Zegara, którego Android nie otworzy na prośbę apki w tle. Apka jawnie przekazuje swój przywilej otwierania ekranów z tła (`ActivityOptions`, Android 14+): wystarczy powiązane urządzenie, a bez niego, ze zgodą „wyświetlanie nad innymi”, naciska przycisk z własnego, niewidocznego na ułamek sekundy ekranu.

**Aktualizacje** ([`Updater.kt`](app/src/main/java/cloud/kanvos/battwidget/Updater.kt), [`WatchUpdater.kt`](wear/src/main/java/cloud/kanvos/battwidget/WatchUpdater.kt))

- Raz dziennie (WorkManager) i po **Sprawdź aktualizacje** telefon pyta API GitHuba o najnowsze wydanie i pobiera APK telefonu.
- Przed instalacją sprawdza nazwę pakietu, wyższy `versionCode` i certyfikat podpisu względem zainstalowanej apki, potem instaluje przez `PackageInstaller`. Ze zgodą na „instalowanie nieznanych aplikacji” i `USER_ACTION_NOT_REQUIRED` apka aktualizująca samą siebie nie potrzebuje potwierdzenia (Android 12+).
- Zegarek zawsze dostaje wersję telefonu: telefon pobiera APK zegarka ze swojego wydania i wystawia je jako zasób DataItemu `/update/watch`. Data Layer dostarcza go, gdy zegarek jest w zasięgu. Zegarek sprawdza paczkę tak samo, sam ją instaluje i zgłasza wynik na `/update/status`.

## Wymagania

- Telefon z Androidem 13+ i usługami Google.
- Zegarek z Wear OS 3+ sparowany z tym telefonem.
- Galaxy Buds+ lub nowsze (protokół z nagłówkiem 0xFD/0xDD). Pierwsze Galaxy Buds (2019) nie są obsługiwane.

Testowane na Pixel 11 Pro (Android 17), Pixel 10a, Galaxy Watch7 (Wear OS 6), Galaxy Watch4, Galaxy Buds2 i Galaxy Buds FE.

## Budowanie

Potrzebne: JDK 17+ i Android SDK z platformą 37.2. Wystarczy wersja command-line, Android Studio nie jest wymagane.

```bash
echo "sdk.dir=/ścieżka/do/android-sdk" > local.properties
./gradlew assembleDebug
```

Wynik:
- `app/build/outputs/apk/debug/app-debug.apk` – telefon
- `wear/build/outputs/apk/debug/wear-debug.apk` – zegarek

Wersja release (R8, ~3 MB zamiast ~40 MB) potrzebuje klucza podpisu. Jego ścieżkę i hasło
podaje się w `~/.gradle/gradle.properties`, nigdy w repo:

```properties
BATTWIDGET_KEYSTORE=/ścieżka/do/klucza.jks
BATTWIDGET_KEYSTORE_PASSWORD=...
```

```bash
./gradlew assembleRelease
```

Telefon i zegarek muszą być podpisane tym samym kluczem. Aktualizacja zainstalowanej apki
wymaga też tego samego klucza co poprzednia wersja.

Testy jednostkowe (parser ramek Buds, nazwy urządzeń, porównywanie wersji):

```bash
./gradlew :app:testDebugUnitTest
```

## Instalacja

Obie apki muszą być podpisane **tym samym kluczem**, inaczej Data Layer ich nie połączy. Buildy debug z jednego komputera spełniają ten warunek.

1. **Zegarek:** Ustawienia → Opcje programisty → Debugowanie bezprzewodowe → „Paruj nowe urządzenie”. Potem:
   ```bash
   adb pair <ip>:<port-parowania> <kod>
   adb connect <ip>:<port>
   adb -s <ip>:<port> install wear/build/outputs/apk/debug/wear-debug.apk
   ```
   Wear OS wyłącza Wi-Fi po zgaszeniu ekranu, więc na czas instalacji trzymaj ekran włączony.
   Aktualny port znajdziesz komendą `adb mdns services`.
2. **Telefon:** przez USB albo tak samo po Wi-Fi:
   ```bash
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

## Pierwsze uruchomienie

1. Otwórz **Battery Rings** na telefonie i nadaj uprawnienia (Bluetooth, powiadomienia).
2. Stuknij **Pozwól działać w tle** i potwierdź **Zezwól**. Bez tego Android nie pozwoli startować odczytu słuchawek w tle.
3. Stuknij **Dodaj widget na ekran główny** albo dodaj go ręcznie: przytrzymaj ekran główny → Widżety → **Battery Rings**.
4. Opcjonalnie stuknij **Instaluj aktualizacje automatycznie**. Żeby aktualizował się też zegarek, wpisz raz: `adb shell appops set cloud.kanvos.battwidget REQUEST_INSTALL_PACKAGES allow`.

Ekran apki pokazuje bieżący stan i dziennik zdarzeń. Tagi w logcat to `BattWidget` (telefon) i `BattWidgetWear` (zegarek).

## Znane ograniczenia

- **Plugin Galaxy Buds w Galaxy Wearable** może zajmować ten sam kanał RFCOMM. Wtedy widget pokaże jedną wartość zamiast L/P/etui, a dziennik zgłosi błąd RFCOMM.
- **Poziom etui** słuchawki znają tylko wtedy, gdy siedzą w otwartym etui. Poza nim widget pokazuje ostatni znany odczyt jako `~X%`, a przed pierwszym odczytem „—”. Zamknięte etui rozłącza słuchawki od telefonu.
- **Bateria zegarka bez ładowarki** odświeża się co ~15 minut albo po dotknięciu widgetu.
- Systemowy odczyt baterii słuchawek korzysta z ukrytego API Androida. Może przestać działać w przyszłych wersjach systemu. Odczyt L/P/etui go nie potrzebuje.

## Podziękowania

Format ramek i układ wiadomości statusu Galaxy Buds pochodzą z reverse engineeringu w projekcie
[GalaxyBudsClient](https://github.com/timschneeb/GalaxyBudsClient) (Tim Schneeberger, GPL-3.0).
Kod w tym repo jest napisany od zera. Z tamtego projektu wzięty jest tylko opis protokołu.

## Znaki towarowe

Battery Rings to niezależny projekt hobbystyczny. Nie jest powiązany z Samsung Electronics ani Google, nie jest przez nie
sponsorowany ani zatwierdzony. Galaxy, Galaxy Buds i Galaxy Watch są znakami towarowymi Samsung Electronics Co., Ltd.,
a Android, Wear OS i Pixel są znakami towarowymi Google LLC. Nazwy te służą wyłącznie do wskazania, z jakimi
urządzeniami apka współpracuje.

## Licencja

[Apache License 2.0](LICENSE). Oprogramowanie jest dostarczane „tak jak jest”, bez żadnych gwarancji.
