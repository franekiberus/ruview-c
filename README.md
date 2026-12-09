# RuView-C3 (eksperymentalny)

Port strumieniowania CSI z [RuView](https://github.com/ruvnet/RuView) na ESP32-C3 SuperMini.
**Stan: APK i BIN budują się w GitHub Actions (pliki w Releases). Nie były jeszcze testowane na płytce ani telefonie.**

## Pobieranie
[RuView-C3.apk](../../releases/latest/download/RuView-C3.apk) · [RuView-C3.bin](../../releases/latest/download/RuView-C3.bin)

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

## Panel w aplikacji
Ciemny panel pokazuje RSSI, wariancję RSSI i wskaźnik **RUCH / SPOKÓJ** z prawdziwych pomiarów CSI. Najpierw naciśnij „Kalibruj pusty pokój” (10 s bez ruchu w pobliżu płytki i routera). Panel wykrywa zmianę sygnału względem tej kalibracji. Nie pokazuje liczby osób, pozycji, pozy ani tętna: ESP32-C3 tego nie zapewnia.

## Działanie w tle
Po „Start podglądu” aplikacja uruchamia usługę w tle (powiadomienie „RuView-C3” z przyciskiem Zatrzymaj). Odbiera dane także przy wyłączonym ekranie, liczy ruch i wysyła powiadomienie „Wykryto ruch” (po kalibracji). Nasłuchuje na UDP 5005, więc w polu „IP serwera” możesz podać IP telefonu. Zalecane: wyłącz oszczędzanie baterii dla aplikacji (Ustawienia → Aplikacje → RuView-C3 → Bateria → Bez ograniczeń), bo producenci telefonów potrafią zabijać usługi.
To uproszczony odpowiednik serwera: nie uruchamia oryginalnego serwera RuView (Rust) i nie ma jego interfejsu WWW.
