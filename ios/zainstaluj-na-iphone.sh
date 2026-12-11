#!/bin/zsh
# Buduje Rozmowy i instaluje je na podłączonym iPhonie (kabel albo ta sama sieć Wi-Fi).
# Wymaga: Xcode z zalogowanym Apple ID (Settings → Accounts) i tryb dewelopera na iPhonie.
# Z darmowym kontem Apple aplikacja działa 7 dni – wtedy uruchom ten skrypt ponownie.
set -euo pipefail
cd "$(dirname "$0")"

TEAM=$(security find-certificate -c "Apple Development" -p 2>/dev/null \
  | openssl x509 -noout -subject -nameopt multiline 2>/dev/null \
  | awk -F' = ' '/organizationalUnitName/{print $2}')
if [[ -z "$TEAM" ]]; then
  echo "Brak certyfikatu Apple Development. Zaloguj się w Xcode → Settings → Accounts i wybierz zespół w projekcie."
  exit 1
fi

DEVICE=$(xcrun devicectl list devices 2>/dev/null | awk '/iPhone/ && !/simulated/ && /available|connected/ {for (i=1;i<=NF;i++) if ($i ~ /^[0-9A-F]{8}-[0-9A-F]{16}$/) {print $i; exit}}')
if [[ -z "$DEVICE" ]]; then
  echo "Nie widzę iPhone'a. Podłącz go kablem albo do tej samej sieci Wi-Fi i odblokuj."
  exit 1
fi

echo "Buduję Rozmowy…"
xcodegen -q
xcodebuild -project Rozmowy.xcodeproj -scheme Rozmowy -destination "id=$DEVICE" -derivedDataPath build \
  -allowProvisioningUpdates DEVELOPMENT_TEAM="$TEAM" CODE_SIGN_STYLE=Automatic -quiet build

echo "Instaluję na iPhonie…"
xcrun devicectl device install app --device "$DEVICE" build/Build/Products/Debug-iphoneos/Rozmowy.app >/dev/null
xcrun devicectl device process launch --device "$DEVICE" pl.rozmowy.ios >/dev/null || \
  echo "Zainstalowano. Jeśli iPhone pokaże „Niezaufany deweloper”: Ustawienia → Ogólne → VPN i urządzenia → Ufaj."
echo "Gotowe – Rozmowy są na iPhonie."
