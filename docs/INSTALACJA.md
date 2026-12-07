# Instalacja Battery Rings

[English](INSTALL.md) · **Polski**

Krótka instrukcja instalacji na telefonie i zegarku bez budowania czegokolwiek.

Potrzebne są **dwa pliki** ze strony [Releases](../../../releases/latest). Obie apki muszą pochodzić z tego samego wydania, bo inaczej się nie dogadają:

| Plik | Gdzie instalujesz |
|---|---|
| `battery-rings-phone-vX.apk` | telefon (Android 13 lub nowszy) |
| `battery-rings-watch-vX.apk` | zegarek Galaxy Watch4 lub nowszy (Wear OS 3+) |

Działa z każdym zegarkiem na Wear OS sparowanym z telefonem. Słuchawki Galaxy Buds są opcjonalne: jeśli ich nie masz, widget pokaże sam zegarek.

Apka mówi w języku telefonu (polski albo angielski). Język możesz też wybrać w **Ustawienia → Aplikacje → Battery Rings → Język**.

---

## 1. Telefon

1. Otwórz plik `battery-rings-phone-…apk` na telefonie, na przykład prosto z Messengera, WhatsAppa albo z Pobranych.
2. Android zapyta, czy pozwolić tej aplikacji instalować inne apki. Zezwól.
3. Jeśli Play Protect ostrzeże o nieznanej aplikacji, wybierz **Więcej szczegółów → Zainstaluj mimo to**. To normalne przy apkach spoza Sklepu Play.
4. Otwórz **Battery Rings** i stuknij **Nadaj uprawnienia**: Bluetooth (urządzenia w pobliżu) i powiadomienia.
5. Dodaj widget: stuknij w apce **Dodaj widget na ekran główny** i potwierdź. Możesz też ręcznie przytrzymać palec na pustym miejscu ekranu głównego → **Widżety** → **Battery Rings**.

Masz Galaxy Buds? Stuknij jeszcze w apce **Pozwól działać w tle** i potwierdź **Zezwól**. Dzięki temu bateria L/P/etui odświeża się w tle, bez otwierania apki. Potem raz włóż słuchawki do etui i zostaw otwarte wieczko na kilka sekund. Słuchawki znają poziom etui tylko wtedy, gdy są w środku, a apka go zapamięta. Poza etui widget pokaże ostatni odczyt jako `~X%`.

---

## 2. Zegarek

Zegarek nie ma Sklepu Play dla takich plików, więc apkę wgrywa się przez **debugowanie bezprzewodowe**. To jednorazowa sprawa na ~5 minut.

### Włącz opcje programisty na zegarku

1. Na zegarku: **Ustawienia → Informacje o zegarku → Oprogramowanie**.
2. Stuknij **Wersja oprogramowania** 7 razy, aż pojawi się komunikat o trybie programisty.
3. Wróć do **Ustawień**. Na dole są teraz **Opcje programisty**. Włącz w nich **Debugowanie ADB** i **Debugowanie bezprzewodowe**.
4. Zegarek i komputer (albo telefon, patrz niżej) muszą być w **tej samej sieci Wi-Fi**.

### Sposób A: z komputera (najpewniejszy)

Na komputerze z [Android platform-tools](https://developer.android.com/tools/releases/platform-tools) (`adb`):

1. Na zegarku: **Debugowanie bezprzewodowe → Paruj nowe urządzenie**. Zegarek pokaże adres IP:port i 6-cyfrowy kod.
2. Na komputerze:
   ```bash
   adb pair <IP>:<port z okienka parowania> <kod>
   adb connect <IP>:<port z ekranu Debugowanie bezprzewodowe>
   adb install battery-rings-watch-…apk
   ```
3. Trzymaj ekran zegarka włączony do końca instalacji. Wear OS wyłącza Wi-Fi po zgaszeniu ekranu.

### Sposób B: z samego telefonu

Są apki ze Sklepu Play, które robią to samo co komputer, tylko z telefonu. Na przykład [Wear APK Install](https://www.androidauthority.com/wear-apk-install-app-3621609/), [WearLoad](https://wearload.github.io/index_en.html) albo [AnExplorer](https://anexplorer.io/features/apk-installer/watch-wear). Każda prowadzi przez parowanie z kodem z zegarka, tak jak wyżej, a potem wysyła plik `battery-rings-watch-…apk`. Nie testowaliśmy ich z tą apką.

### Po instalacji

Póki zegarek jest jeszcze połączony, wpisz jeszcze jedną komendę. Dzięki niej telefon będzie później sam aktualizował apkę na zegarku (patrz [Aktualizacje](#5-aktualizacje)). Zegarek nie ma ekranu ustawień dla tej zgody:

```bash
adb shell appops set cloud.kanvos.battwidget REQUEST_INSTALL_PACKAGES allow
```

Na zegarku nic nie trzeba uruchamiać, bo apka nie ma ekranu. Debugowanie bezprzewodowe możesz z powrotem wyłączyć.

Otwórz apkę na telefonie. Po kilku sekundach powinna pokazać baterię zegarka, a widget się wypełni.

---

## 3. Tryby z zegarkiem (opcjonalnie)

Zegarek idzie za trybami, które już masz na telefonie, i odwrotnie. Apka nie dodaje własnych trybów: Android nie pozwala apkom włączać ani nawet widzieć trybów, które utworzył ktoś inny, więc rozpoznaje je po tym, co robią.

**Telefon:** w Battery Rings włącz **Tryby z zegarkiem**, a potem:
1. Stuknij **Zezwól na dostęp do „Nie przeszkadzać”**.
2. Stuknij **Wykrywaj Porę snu Pixela** i zezwól na dostęp do powiadomień. Apka czyta tylko powiadomienie Pory snu z Cyfrowej równowagi. Android może nazwać to ustawieniem z ograniczeniami (apka spoza Sklepu Play): **Informacje o aplikacji → ⋮ → Zezwól na ustawienia z ograniczeniami** i spróbuj jeszcze raz.
3. Jeśli Twój tryb Kino włącza się z wydarzeń w kalendarzu, zezwól na dostęp do kalendarza i wybierz ten kalendarz w **Kino z kalendarza**.

**Zegarek:** zegarek nie ma ekranu do tych uprawnień, więc nadaj je raz z komputera, przez to samo debugowanie bezprzewodowe co przy instalacji:

```bash
adb shell pm grant cloud.kanvos.battwidget android.permission.WRITE_SECURE_SETTINGS
adb shell cmd notification allow_dnd cloud.kanvos.battwidget
adb shell appops set cloud.kanvos.battwidget SYSTEM_ALERT_WINDOW allow
adb shell cmd notification allow_listener cloud.kanvos.battwidget/cloud.kanvos.battwidget.SleepCoverService
```

Dwie ostatnie pozwalają apce pokazywać jej ekran snu (godzina i przycisk **Wyłącz**) przy każdym wybudzeniu zegarka, dopóki trwa Sen z telefonu. **Wyłącz** kończy Sen na zegarku i Porę snu na telefonie. Apka nie czyta powiadomień zegarka. Uprawnienia zostają do odinstalowania apki, aktualizacje ich nie kasują.

Jak to działa:

| Na telefonie | Na zegarku |
|---|---|
| Pora snu (Cyfrowa równowaga) | tryb snu |
| wyciszenie w trakcie wydarzenia z wybranego kalendarza | Kino |
| każde inne wyciszenie: DND albo inny tryb | Nie przeszkadzać |

Z zegarka na telefon:
- Sen, Kino albo Nie przeszkadzać włączone na zegarku wyciszają telefon trybem Nie przeszkadzać. Android 15+ pokazuje go jako tryb z nazwą apki.
- Wyłączenie Snu na zegarku wyłącza też Porę snu na telefonie.
- Kina z kalendarza nie wyłączysz z zegarka, bo to nie jest tryb apki. Skończy się razem z wydarzeniem.

Sprawdzone na Pixelu z Androidem 17 i Galaxy Watch7 z One UI Watch (Wear OS 6). Na innych zegarkach Sen i Kino mogą się nie przełączać.

---

## 4. Budzik na zegarku (opcjonalnie)

Gdy w telefonie dzwoni budzik, zegarek dzwoni razem z nim: wibruje i pokazuje godzinę z przyciskami **Wyłącz** i **Drzemka**. To, co stukniesz na zegarku, dzieje się też na telefonie, a wyłączenie budzika na telefonie ucisza zegarek. Działa z każdą apką zegara na telefonie (Zegar Google, Zegar Samsunga i inne), bo apka rozpoznaje dzwoniący budzik po jego powiadomieniu.

**Telefon:** w Battery Rings włącz **Budzik na zegarku**. Jeśli apka nie ma jeszcze dostępu do powiadomień (tego samego co przy wykrywaniu Pory snu), stuknij **Zezwól na dostęp do powiadomień**. Apka patrzy tylko na powiadomienie dzwoniącego budzika. Jeśli karta pokazuje **Zezwól na wyświetlanie nad innymi aplikacjami**, stuknij też ten przycisk: budziki z rutyną, np. budzik Pory snu z Cyfrowej równowagi, wyłączają się ekranem Zegara, a apka otworzy ten ekran z zegarka tylko z tą zgodą. **Wypróbuj na zegarku** od razu uruchamia dzwonek na zegarku, a dziennik zdarzeń pokaże potem, który przycisk stuknąłeś.

**Zegarek:** żeby otworzyć ekran budzika nad tarczą, apka potrzebuje tego samego uprawnienia co ekran snu. Jeśli nie nadałeś go przy [Trybach z zegarkiem](#3-tryby-z-zegarkiem-opcjonalnie), uruchom raz:

```bash
adb shell appops set cloud.kanvos.battwidget SYSTEM_ALERT_WINDOW allow
```

Bez tego zegarek tylko wibruje i milknie, gdy budzik ucichnie na telefonie.

- Zegarek dzwoni tylko wtedy, gdy jest połączony z telefonem. Budzik w telefonie dzwoni tak czy inaczej.
- Nieruszany zegarek milknie razem z budzikiem w telefonie, najpóźniej po 10 minutach.

Sprawdzone na Pixelu z Androidem 17 i Zegarem Google oraz Galaxy Watch7.

---

## 5. Aktualizacje

Od wersji 0.5.0 apka sama się aktualizuje ze strony [Releases](../../../releases/latest), na telefonie i na zegarku.

- Telefon sprawdza nową wersję raz dziennie. **Sprawdź aktualizacje** w apce sprawdza od razu i mówi, czy jest nowa wersja, czy masz najnowszą.
- Stuknij raz **Instaluj aktualizacje automatycznie**. Android zapyta, czy Battery Rings może instalować aplikacje, zezwól. Od tej chwili nowe wersje instalują się same, a przycisk znika. Bez tej zgody dostajesz tylko powiadomienie i instalujesz przyciskiem **Zaktualizuj do X** w apce.
- Zegarek dostaje tę samą wersję co telefon. Telefon wysyła mu ją przez połączenie Bluetooth/Wi-Fi, które już mają, a zegarek sam ją instaluje. Wymaga to jednorazowej komendy `appops` z [Po instalacji](#po-instalacji). Wersję zegarka i stan jego aktualizacji telefon pokazuje w karcie **Aktualizacje**.
- Przed instalacją apka sprawdza, czy plik to Battery Rings, czy jest nowszy i czy ma ten sam podpis co zainstalowana apka. Niczego innego Android i tak nie zainstaluje.
- To sprawdzanie i pobieranie z GitHuba to jedyny dostęp apki do internetu.

Wersje 0.4.0 i starsze nie mają aktualizatora, więc 0.5.0 trzeba raz zainstalować ręcznie, na telefonie i na zegarku, tak jak wyżej. Wcześniej nadane uprawnienia zostają.

---

## Co jeśli…

- **Widget pokazuje „Brak połączonych urządzeń”:** stuknij w niego, żeby odświeżyć. Sprawdź, czy zegarek jest połączony z telefonem w Galaxy Wearable.
- **Zegarek nie pokazuje się wcale:** apki na telefonie i zegarku muszą być z tego samego wydania. Ich podpisy muszą się zgadzać.
- **Bateria zegarka się nie zmienia:** bez ładowarki odświeża się co ~15 minut albo po stuknięciu w widget. Na ładowarce aktualizuje się na bieżąco i pokazuje ⚡.
- **Zegarek nie dzwoni razem z budzikiem w telefonie:** sprawdź, czy **Budzik na zegarku** jest włączony i ma dostęp do powiadomień, a potem stuknij **Wypróbuj na zegarku**. Jeśli zegarek tylko wibruje, bez ekranu, brakuje mu komendy `appops` z sekcji [Budzik na zegarku](#4-budzik-na-zegarku-opcjonalnie).
- **Zegarek się nie aktualizuje:** karta **Aktualizacje** na telefonie mówi dlaczego. Zwykle brakuje jednorazowej komendy `appops` z [Po instalacji](#po-instalacji) albo zegarek jest poza zasięgiem. Aktualizacja czeka na telefonie i przejdzie, gdy zegarek wróci.
- **Android nie chce zainstalować apki na telefonie:** zainstaluj ją z komputera tak jak na zegarek, czyli `adb install battery-rings-phone-…apk` z włączonym debugowaniem na telefonie.

Ekran apki na telefonie ma **Dziennik**, w którym widać, co się dzieje. Przyda się przy zgłaszaniu problemu.
