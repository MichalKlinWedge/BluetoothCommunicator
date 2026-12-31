# Rodzinny Czat

Komunikator na Androida 8+ działający przez Bluetooth, bez internetu: rozmowa grupowa, rozmowy prywatne i zdjęcia.
Rozmowy i zdjęcia nigdy nie trafiają do internetu. Sieć służy tylko do pobierania aktualizacji aplikacji z GitHuba.

## Przygotowanie w domu

1. Pobierz [RodzinnyCzat.apk](https://github.com/MichalKlinWedge/BluetoothCommunicator/releases/latest/download/RodzinnyCzat.apk)
   i zainstaluj na wszystkich telefonach. Android zapyta o zgodę na instalację z przeglądarki.
2. Jedna osoba wybiera „Załóż rodzinę”.
3. Dodawanie telefonu: na telefonie z rodziny otwórz „Dodaj osobę” i zezwól na widoczność. Na nowym wybierz
   „Dołącz, skanując kod”. Telefony znajdą się same; potwierdź parowanie na obu i poczekaj na napis „Połączono”.
4. Na każdym telefonie zgódź się na wyłączenie oszczędzania baterii.
5. Włącz tryb samolotowy, włącz z powrotem Bluetooth i wyślij próbną wiadomość oraz zdjęcie.

Jeśli któreś dwa telefony nie widzą się bezpośrednio, sparuj je ze sobą ręcznie.
Przebieg połączeń i prędkość zdjęć pokazuje Ustawienia → Dziennik połączeń.

## Ostatnia dostępność i położenie

Lista osób i nagłówek rozmowy pokazują, kiedy telefon był ostatnio w zasięgu kogoś z rodziny (z dokładnością do około minuty).
Rozmowa prywatna pokazuje też ostatnie położenie z GPS; dotknięcie otwiera mapę.

Położenie wysyła tylko telefon, którego właściciel włączył to w aplikacji. GPS pracuje co 2 minuty i tylko wtedy, gdy ktoś jest
w zasięgu. Położenie widzi cała rodzina, a wyłączenie usuwa je z pozostałych telefonów przy następnym połączeniu.
Gdy system sam wznowi aplikację w tle, GPS rusza dopiero po jej otwarciu. Potrzebna jest wersja 1.4 na obu telefonach.

## Aktualizacje

Aplikacja przy otwarciu sprawdza najnowsze wydanie na GitHubie (najwyżej raz na 6 godzin) i przez Wi-Fi sama pobiera APK.
Instalację trzeba potwierdzić. Nowe wydanie: zwiększ `versionCode` i `versionName`, a tag nazwij `v` + `versionName`.

## Budowanie

```
gradlew :app:testDebugUnitTest :app:assembleRelease
```

APK jest podpisany kluczem debug z `~/.android/debug.keystore`. Zachowaj ten plik: bez niego
nowa wersja nie zainstaluje się na starej i trzeba będzie usunąć rozmowy.

## Kod

- `core/` – protokół, szyfrowanie, baza i synchronizacja; nie zna Bluetooth, testowany na gniazdach TCP.
- `bt/` – połączenia RFCOMM, usługa w tle, powiadomienia.
- `ui/` – ekrany.

Klucz rodziny z kodu QR szyfruje każde połączenie. Rozmowy prywatne są dodatkowo szyfrowane dla odbiorcy
(ECDH P-256 + AES-GCM), więc telefon pośredniczący ich nie odczyta. Pośrednik widzi, kto do kogo pisze.
