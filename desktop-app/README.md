# Rozmowy — samodzielna aplikacja desktopowa

To osobna aplikacja komputerowa na macOS i Windows. Nie wymaga Androida ani Android Studio. Otwiera wersję Rozmów w oddzielnym oknie programu i łączy się z Internetem, aby korzystać z tych samych kont i rozmów.

## Gotowe paczki

- **Mac Apple Silicon (M1/M2/M3/M4):** `releases/Rozmowy-1.0.0-arm64-mac.zip`
- **Mac Intel:** `releases/Rozmowy-1.0.0-mac.zip`
- **Windows 64-bit:** `releases/Rozmowy-Windows-x64.zip`

### Instalacja na Macu

1. Rozpakuj odpowiedni plik dla swojego Maca.
2. Przenieś `Rozmowy.app` do folderu **Aplikacje**.
3. Otwórz Rozmowy. Jeśli macOS pokaże ostrzeżenie o aplikacji od niezidentyfikowanego twórcy, kliknij aplikację prawym przyciskiem, wybierz **Otwórz** i potwierdź.

### Uruchomienie na Windowsie

1. Rozpakuj `Rozmowy-Windows-x64.zip` do jednego folderu.
2. Otwórz `win-unpacked` i uruchom `Rozmowy.exe`.

Paczki nie są podpisane certyfikatem deweloperskim. Windows może pokazać ostrzeżenie SmartScreen; na Macu może być potrzebne ręczne potwierdzenie pierwszego uruchomienia.

## Budowanie aplikacji

Wymagany Node.js. W tym folderze uruchom:

```sh
npm install
npm run start
```

Budowanie paczek:

```sh
npm run pack:mac
npm run pack:windows
```

Wyniki pojawią się w `dist/`. Paczka Windows wymaga uruchomienia skryptu na Windowsie lub macOS; zbudowaną paczkę Windows x64 dołączono w `releases/`.
