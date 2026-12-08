# RuView-C3 (eksperymentalny)

Port strumieniowania CSI z [RuView](https://github.com/ruvnet/RuView) na ESP32-C3 SuperMini.
**Stan: nie powstał jeszcze żaden BIN ani APK; kod nie był testowany na sprzęcie.** Sprawdzono: testy na komputerze (`sh tests/run.sh`), zgodność ramki z parserem serwera RuView oraz kontrolę składni/typów z zamiennikami części SDK.

## Jak uzyskać RuView-C3.apk i RuView-C3.bin
1. Utwórz na GitHubie nowe repozytorium (gałąź `main`).
2. Wgraj całą zawartość tego folderu, łącznie z ukrytym katalogiem `.github`.
3. Zakładka **Actions** → „Build RuView-C3” (rusza po wgraniu; można też „Run workflow”).
4. Po zielonym wyniku oba pliki są w zakładce **Releases**.

Jeśli build się nie powiedzie, skopiuj log błędu z Actions.

## Flashowanie
    esptool.py --chip esp32c3 write_flash 0x0 RuView-C3.bin
Gdy płytka nie jest wykrywana: przytrzymaj BOOT, naciśnij RESET, puść BOOT.
Flashowanie scalonego obrazu kasuje zapisaną konfigurację.

## Pierwsze uruchomienie
1. Otwórz port szeregowy USB (115200). Co 10 s pojawia się `code=XXXXXXXX`.
2. Połącz telefon z siecią `RuView-C3-xxxx`, hasłem jest ten kod.
3. W aplikacji: IP `192.168.4.1`, kod, dane sieci 2,4 GHz, IP serwera, „Zapisz w urządzeniu”.
4. Przełącz telefon na tę samą sieć domową, wpisz IP urządzenia (z listy routera lub logu), „Start podglądu”.

Reset konfiguracji: przytrzymaj BOOT przez 3 s podczas pracy.
Brak połączenia z routerem przez 30 s włącza ponownie sieć konfiguracyjną.

## Co działa na C3, a co nie
| Funkcja | Stan |
|---|---|
| CSI (LLTF, 64 podnośne, I/Q 8-bit) od routera | zaimplementowane |
| RSSI, poziom szumu | zaimplementowane |
| UDP w formacie ADR-018 (`0xC5110001`) | zaimplementowane |
| Przetwarzanie na urządzeniu (oddech, tętno, obecność, WASM) | **pominięte**; RuView uznaje C3 za zbyt słaby (jeden rdzeń) |
| Estymacja pozy, wiele anten, 5 GHz | **niedostępne** w tym porcie (C3: 1 antena, 2,4 GHz) |
| mmWave, mesh, OTA, wyświetlacz | pominięte |

Oficjalny RuView **nie wspiera** ESP32-C3. Zgodny jest format ramek, nie gwarancja jakości
analizy po stronie serwera (modele mogą zakładać inną liczbę podnośnych lub częstotliwość).
Częstotliwość ramek zależy od routera (cel: ok. 20/s).

## Bezpieczeństwo
Brak OTA i trybu promiscuous. Zapis konfiguracji i subskrypcja wymagają kodu urządzenia.
HTTP i UDP nie są szyfrowane: używaj tylko w zaufanej sieci. `/status` jest dostępny bez kodu.
APK jest podpisany kluczem debug (do testów, nie do sklepu).
