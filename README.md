# Rozmowy

**Polski komunikator na Androida, Maca i Windowsa.** Czaty prywatne i grupowe, rozmowy głosowe i wideo, mapa znajomych, relacje, przestrzenie z kanałami oraz dodawanie znajomych przez zbliżenie telefonów i potrząśnięcie.

Aktualna wersja: **1.12** · Android 7.0+ · interfejs po polsku

<p align="center">
  <img src="docs/screenshots/01-kontakty.png" width="240" alt="Lista kontaktów">
  <img src="docs/screenshots/02-mapa.png" width="240" alt="Mapa znajomych">
  <img src="docs/screenshots/03-ustawienia.png" width="240" alt="Ustawienia">
</p>

## Pobierz

Gotowe pliki są w zakładce **[Releases](../../releases)**:

| Platforma | Plik |
|---|---|
| Android | `Rozmowy.apk` |
| Mac (Apple Silicon M1–M4) | `Rozmowy-mac-arm64.zip` |
| Mac (Intel) | `Rozmowy-mac-intel.zip` |
| Windows 64-bit | `Rozmowy-windows-x64.zip` |

Można też korzystać w przeglądarce: **[rozmowy-android.web.app](https://rozmowy-android.web.app)**.

**Android:** pobierz `Rozmowy.apk` na telefon, otwórz go i zezwól na instalację z tego źródła. Kolejne wersje aplikacja pobiera sama (ikona aktualizacji na liście kontaktów).

**Mac:** rozpakuj ZIP, przenieś `Rozmowy.app` do Aplikacji. Jeśli macOS ostrzeże o nieznanym twórcy, kliknij aplikację prawym przyciskiem i wybierz **Otwórz**.

**Windows:** rozpakuj cały folder i uruchom `Rozmowy.exe`.

## Funkcje

**Rozmowy**
- konta e-mail i hasło, dodawanie osób z kontaktów telefonu albo po adresie e-mail
- przelogowanie na inne konto i lista ostatnio używanych kont przy logowaniu (bez haseł)
- tryb szkolny: szkoła wydaje loginy (w aplikacji albo hurtowo w [panelu szkoły](https://rozmowy-android.web.app/szkola.html)), czat klasy, ogłoszenia nauczyciela, wyciszanie i usuwanie wiadomości; uczeń pisze tylko z osobami ze swojej szkoły
- czaty prywatne i grupowe na żywo, odpowiedzi na wiadomości, reakcje
- rozmowy głosowe i wideo – jeden na jeden oraz grupowe do 6 osób
- **telefon SIP** – podłączasz własne konto SIP od operatora (serwer, login, hasło) i dzwonisz na zwykłe numery oraz odbierasz połączenia na swój numer; dane konta zostają tylko na telefonie (wyłączone w Rozmowach Kids i na loginach szkolnych)
- relacje tekstowe znikające po 24 godzinach
- przestrzenie z kanałami tekstowymi (jak serwery w Discordzie)

**Znajomi w pobliżu**
- **mapa znajomych** – widzisz siebie i osoby, które udostępniają Ci położenie, z odległością, czasem ostatniej aktualizacji i poziomem baterii; bez emotek i „zaczepek”
- **tryb ducha** jednym przełącznikiem oraz wybór, kto Cię widzi
- **dodawanie przez zbliżenie** – włącz w Ustawieniach (u obu osób), zbliżcie telefony na ok. metr i potrząśnijcie nimi

**Rozmowy Kids**
- konto dla dziecka zakłada rodzic, logując się swoim kontem; ustawia kontrolę rodzicielską (rozmowy, grupy, relacje, komputer, kto widzi położenie dziecka)
- każdego nowego znajomego dziecka zatwierdza rodzic w swojej aplikacji; może też usuwać znajomych dziecka
- kolorowa ikona „r.” na telefonie z kontem Kids
- dziecko pisze i dzwoni tylko do zatwierdzonych osób – pilnują tego reguły bazy, nie tylko aplikacja

**Komputer**
- aplikacja na Maca i Windowsa oraz wersja w przeglądarce, na tych samych kontach
- logowanie na komputerze kodem QR zatwierdzanym na telefonie; połączone komputery można wylogować z telefonu

**Aktualizacje**
- aplikacja na Androida sama sprawdza i pobiera nowe wersje (OTA)

## Budowanie ze źródeł

Wymagania: Android Studio z JDK 21 (JDK 25 nie jest jeszcze obsługiwane przez kompilator Kotlina w tym projekcie).

```sh
./gradlew assembleDebug
```

APK pojawi się w `app/build/outputs/apk/debug/Rozmowy.apk`.

Aplikację komputerową buduje się w folderze `desktop-app` (Electron):

```sh
cd desktop-app
npm install
npm run pack:mac
npm run pack:windows
```

## Jak to działa

| Część | Technologia |
|---|---|
| Android | Kotlin, Jetpack Compose |
| Konta i baza | Firebase Authentication, Cloud Firestore (region Warszawa) |
| Rozmowy głosowe i wideo | WebRTC (sygnalizacja przez Firestore, serwery STUN Google) |
| Mapa | OpenStreetMap (osmdroid) |
| Zbliżenie telefonów | Bluetooth Low Energy + czujnik ruchu |
| Wersja komputerowa | aplikacja webowa w Firebase Hosting, opakowana w Electron |

Struktura repozytorium:

```
app/            aplikacja na Androida
ota-site/       wersja webowa, strona aktualizacji i manifest OTA (Firebase Hosting)
desktop-app/    aplikacja na Maca i Windowsa (Electron)
firestore.rules reguły bezpieczeństwa bazy
backend/        pierwsza wersja czatu w sieci lokalnej (Node.js, nieużywana)
```

Dostęp do danych pilnują reguły w `firestore.rules`: wiadomości widzą tylko uczestnicy rozmowy, położenie – tylko wybrane kontakty, a sesje komputerów wygasają po 30 dniach.

### Własny projekt Firebase

Repozytorium jest połączone z projektem Firebase `rozmowy-android` (plik `app/google-services.json`). Żeby użyć własnego:

1. Utwórz projekt w [konsoli Firebase](https://console.firebase.google.com), dodaj aplikację Android `pl.rozmowy.app` i podmień `app/google-services.json`.
2. Włącz logowanie **E-mail/hasło** i **Anonimowe** (to drugie dla logowania QR na komputerze).
3. Utwórz bazę Cloud Firestore.
4. Opublikuj reguły i stronę: `firebase deploy --only hosting,firestore:rules`.

### Wydawanie nowej wersji

1. Zwiększ `versionCode` i `versionName` w `app/build.gradle.kts` (poprawki: 1.8.1, 1.8.2…, nowe funkcje: 1.9).
2. Zbuduj APK **tym samym kluczem podpisującym** – inaczej Android odrzuci aktualizację.
3. Spakuj APK jako `Rozmowy.apk` do `ota-site/Rozmowy-update.zip` i zmień wersję w `ota-site/update.json`.
4. `firebase deploy --only hosting,firestore:rules`
5. Dodaj pliki do nowego wydania w GitHub Releases.

## Regulamin i prywatność

[Regulamin i polityka prywatności](docs/regulamin.md) (RODO) – także na stronie [rozmowy-android.web.app/regulamin.html](https://rozmowy-android.web.app/regulamin.html). Stronę generuje `python3 tools/regulamin_html.py "Administrator" "e-mail"`.

## Ograniczenia

- Powiadomienia push, zdjęcia i pliki nie są jeszcze dostępne (wymagają planu Blaze w Firebase).
- Połączenia przychodzące (także SIP) i aktualizacja położenia działają, gdy aplikacja jest otwarta.
- Telefon SIP jest w aplikacji na telefon – nie w przeglądarce ani na komputerze.
- Rozmowy korzystają tylko z serwerów STUN – w niektórych sieciach (np. firmowych) połączenie może się nie zestawić bez serwera TURN.
- Odległość „około metra” przy dodawaniu przez zbliżenie jest szacowana po sile sygnału Bluetooth i różni się między telefonami.
- Rozmowy wideo i głosowe są na razie tylko w aplikacji na Androida.
- Wiadomości nie są szyfrowane end-to-end.

## Licencja

Rozmowy są wolnym oprogramowaniem na licencji [GNU GPL v3](LICENSE): możesz je używać, kopiować, zmieniać i rozpowszechniać, o ile udostępniasz kod źródłowy na tej samej licencji.

Połączenia SIP korzystają z [Linphone SDK](https://www.linphone.org) (© Belledonne Communications, GPLv3).
