# Pracovní kilometry – automatická evidence pracovních jízd (Android)

Aplikace sama pozná jízdu autem, změří ji pomocí GPS, rozliší pracovní a soukromé jízdy a každý
1. den v měsíci v 7:00 pošle zaměstnavateli e-mailem přehled pracovních kilometrů za předchozí měsíc.
Běží na pozadí i při zamčeném telefonu, bez internetu, bez serveru a bez Google Play Services.

---

## Obsah

1. [Co aplikace umí](#1-co-aplikace-umí)
2. [Instalace](#2-instalace)
3. [První spuštění](#3-první-spuštění)
4. [Firemní přednastavení a odesílání přehledu](#4-firemní-přednastavení-a-odesílání-přehledu)
5. [Jak to funguje](#5-jak-to-funguje)
6. [Ochrana soukromí](#6-ochrana-soukromí)
7. [Měsíční report](#7-měsíční-report)
8. [Testování a ověření](#8-testování-a-ověření)
9. [Architektura](#9-architektura)
10. [Známá omezení](#10-známá-omezení)

---

## 1. Co aplikace umí

| Požadavek | Řešení |
|---|---|
| Automatická detekce jízdy | Hardwarový senzor „významného pohybu“ probudí aplikaci; GPS ověří rychlost ≥ 20 km/h. Navíc se zdarma využijí polohy, o které požádá jiná aplikace (např. navigace). |
| Měření skutečných km | Součet naměřených úseků: Dopplerovská rychlost z GNSS čipu integrovaná v čase, kontrolovaná rozdílem poloh. V testech na 60 simulovaných jízdách odchylka do ±0,85 %. |
| Na pozadí / zamčený telefon | Trvalá služba typu „location“ s oznámením na liště. |
| Bez internetu | Vše se počítá v telefonu; report počká na připojení. |
| Pracovní vs. soukromé | Pravidla podle typů míst + učení z vašich potvrzení. Nejasná jízda = jedno klepnutí (i přímo z oznámení). |
| Opakující se místa | Místa (domov, pracoviště, ubytování, zákazníci) se rozpoznají automaticky z pobytů; lze je pojmenovat. |
| Postupné učení | Stejná trasa potvrzená 2× shodně → další jízdy se zařadí samy. Místo potvrzené 3× shodně → totéž. |
| Restart telefonu | Sledování se samo obnoví; doba vypnutí se zaeviduje jako výpadek. |
| Baterie | GPS svítí jen při jízdě a krátce při ověřování pohybu. V klidu jen hardwarový senzor. |
| Soukromí | Soukromé jízdy zaměstnavatel nedostane vůbec – ani trasu, ani počet, ani kilometry. |
| Výpadky měření | Nic se nedopočítává. Každý výpadek se eviduje a je vidět v aplikaci i v reportu. |
| Report 1. den v 7:00 | Automaticky na vyskovepraceandel@gmail.com, fronta s opakováním, ochrana proti duplicitám. |
| E-mail pro účetní | Zároveň krátký e-mail panu Jarolímkovi (jarolimek.pavel@hans.cz): součet a km po dnech, podpis Lukáš Anděl. |

Aplikace nemá **žádné běhové závislosti** (žádné AndroidX, Google Play Services ani knihovny třetích stran),
nepotřebuje žádný server a nemá provozní náklady.

---

## 2. Instalace

Požadavky na telefon: **Android 8.0 nebo novější**, GPS.

### Varianta A – sestavení na GitHubu (doporučeno, nic se neinstaluje)

1. Vytvořte na GitHubu nový (klidně soukromý) repozitář a nahrajte do něj obsah této složky.
2. Otevřete záložku **Actions**. Sestavení „Sestavení APK“ se spustí samo (nebo ho spusťte tlačítkem *Run workflow*).
3. Po několika minutách otevřete dokončený běh → sekce **Artifacts** → stáhněte `pracovni-km-apk`.
   Uvnitř je `pracovni-km.apk`. Ve stejném běhu proběhnou i všechny automatické testy (`vysledky-testu`).

**Vlastní podpisový klíč (doporučeno pro firemní nasazení).** Bez něj se APK podepíše ladicím klíčem;
funguje, ale každé sestavení může mít jiný klíč a aktualizace by pak vyžadovala odinstalaci (= ztrátu dat).
Klíč vytvoříte jednou:

```bash
keytool -genkeypair -v -keystore release.jks -alias km -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks > release.jks.b64
```

V repozitáři → *Settings → Secrets and variables → Actions* přidejte:
`KM_KEYSTORE_BASE64` (obsah `release.jks.b64`), `KM_KEYSTORE_PASSWORD`, `KM_KEY_ALIAS` (`km`), `KM_KEY_PASSWORD`.
Soubor `release.jks` bezpečně uschovejte – bez něj nelze vydat aktualizaci.

### Varianta B – Android Studio

1. Nainstalujte [Android Studio](https://developer.android.com/studio) (verze Ladybug 2024.2 nebo novější).
2. *File → Open* → vyberte tuto složku. Studio stáhne Gradle 8.14.3 a Android SDK 35 samo.
3. *Build → Generate Signed App Bundle / APK → APK*, nebo telefon připojte kabelem a stiskněte ▶ Run.

### Varianta C – příkazová řádka

Potřebujete JDK 17 a Android SDK (proměnná `ANDROID_HOME`):

```bash
./gradlew testDebugUnitTest assembleRelease
# výsledek: app/build/outputs/apk/release/app-release.apk
```

### Instalace APK do telefonu

- **Kabelem:** `adb install -r pracovni-km.apk`
- **Bez počítače:** pošlete si APK (e-mail, Disk), otevřete ho v telefonu a povolte
  „Instalace neznámých aplikací“ pro aplikaci, ze které ho otevíráte.
- **Firemně (MDM):** APK lze nasadit přes Intune, Workspace ONE apod. jako soukromou aplikaci.

---

## 3. První spuštění

Po otevření aplikace se zobrazí karta **„Dokončete nastavení“** se 4 kroky (poloha, poloha i v kapse,
upozornění, běh na pozadí). Stačí mačkat modré tlačítko a v systémových oknech potvrdit
(u polohy vybrat **„Povolit vždy“**). Po dokončení karta zmizí a nahoře svítí **„Vše funguje“**.
Pak už zaměstnanec nemusí nic dělat – jen po jízdě odpovědět, jestli byla pracovní.

**Telefony s agresivní úsporou energie** (Xiaomi/Redmi/POCO, Huawei/Honor, OnePlus, Oppo, Realme, Vivo,
některé Samsungy) mohou aplikace na pozadí ukončovat i přes povolení. Doporučení:

- **Xiaomi (MIUI/HyperOS):** Nastavení → Aplikace → Pracovní km → *Automatické spuštění* zapnout; *Úspora baterie* → *Bez omezení*.
- **Samsung:** Nastavení → Péče o baterii → Limity využití na pozadí → přidat do *Aplikace, které nikdy nebudou uspány*.
- **Huawei/Honor:** Baterie → Spouštění aplikací → Pracovní km → *Spravovat ručně*, vše zapnout.
- Návody pro další výrobce: <https://dontkillmyapp.com>

---

## 4. Firemní přednastavení a odesílání přehledu

Zaměstnanec nic nenastavuje. Přednastaveno je:

- jméno zaměstnance **Jan Wáclav** (lze změnit v ⚙ Nastavení),
- příjemce přehledu **vyskovepraceandel@gmail.com**,
- účetní **Pavel Jarolímek <jarolimek.pavel@hans.cz>** (`KM_MAIL_ACCOUNTANT`, prázdná hodnota = neposílat) – dostává
  krátký e-mail „km <měsíc> <rok>“: „Dobrý den, posílám kilometry za měsíc …“, celkem km, přehled po dnech
  a podpis „S pozdravem Lukáš Anděl (automaticky odesláno AI asistentem)“ (`KM_SIGNATURE`).
  Odesílá se z vyskovepraceandel@gmail.com jménem „Výškové práce Anděl“ (`KM_MAIL_FROM_NAME`), takže je vidět
  v Gmailu ve složce Odeslané. Má vlastní záznam ve frontě (klíč `YYYY-MM-ucetni`), takže se také opakuje
  při výpadku internetu a nikdy neodejde dvakrát. Za měsíce před doplněním adresy se zpětně neposílá. Ostrý provoz od `KM_ACCOUNTANT_FROM` = 2027-01: prosinec 2026 je zkušební (přehled jen firmě), první e-mail účetní odejde 1. 2. 2027 za leden.

Přehled odchází přímo z telefonu přes **firemní odesílací e-mailovou schránku** (SMTP). Její přístupové
údaje se do aplikace vloží při sestavení z tajných hodnot repozitáře na GitHubu – nikdy nejsou v kódu
a zaměstnanec je nevidí. V repozitáři → *Settings → Secrets and variables → Actions* přidejte:

| Název | Hodnota pro Gmail vyskovepraceandel@gmail.com |
|---|---|
| `KM_SMTP_HOST` | smtp.gmail.com |
| `KM_SMTP_PORT` | 465 |
| `KM_SMTP_SECURITY` | SSL |
| `KM_SMTP_USER` | vyskovepraceandel@gmail.com |
| `KM_SMTP_PASSWORD` | **heslo aplikace** (16 písmen), ne běžné heslo ke Gmailu |
| `KM_MAIL_FROM` | (nepovinné) jinak se použije `KM_SMTP_USER` |

Gmail tak bude přehled posílat sám sobě. **Heslo aplikace** vytvoříte v účtu Google: Spravovat účet Google →
Zabezpečení → zapnout Dvoufázové ověření → Hesla aplikací → název „Pracovní km“ → Vytvořit. Zobrazí se
16 písmen; vložte je do `KM_SMTP_PASSWORD` (mezery mezi nimi nevadí, aplikace je vynechá). Běžné heslo ke Gmailu nefunguje.

Pak spusťte *Actions → Sestavení APK → Run workflow* a novou verzi nainstalujte. Dokud odesílací údaje
nejsou doplněné, přehledy se v telefonu poctivě připravují a čekají – odejdou hned po instalaci verze s údaji.

Heslo aplikace lze kdykoli v účtu Google zrušit. Je uložené v aplikaci a technicky zdatný člověk by ho
z instalačního souboru dokázal vyčíst – proto heslo aplikace, ne hlavní heslo.

---

## 5. Jak to funguje

### Detekce jízdy (šetrná k baterii)

1. **Klid:** GPS je vypnuté. Aplikace čeká na hardwarový senzor významného pohybu (Android ho má
   v čipu a téměř nic nespotřebuje). Zdarma také „poslouchá“ polohy, které si vyžádaly jiné aplikace.
2. **Ověření:** po pohybu se na max. 2 minuty zapne GPS. Jízda autem je potvrzena třemi polohami
   s rychlostí ≥ 20 km/h (nebo posunem ≥ 250 m touto rychlostí). Chůze či kolo jízdu nespustí.
   Pokud telefon stojí, ověřování skončí dřív; opakované neúspěšné pokusy se prodlužují (0–3 min).
3. **Záznam:** GPS každé 2 s. Do jízdy patří i polohy z ověřovací fáze (nic se neztratí).
4. **Konec:** vozidlo stojí 4 minuty v okruhu 80 m, nebo 4 minuty není signál (podzemní garáž).
   Koncem jízdy je poslední okamžik pohybu. Pohyby kratší než 300 m se zahodí (falešné detekce).

### Měření vzdálenosti (nic se neodhaduje)

- Mají-li polohy **rychlost z GNSS** (Dopplerovské měření, standardně u GPS v telefonech), vzdálenost
  je integrál rychlosti v čase mezi po sobě jdoucími polohami (max. 5 s od sebe). Tato metoda není
  zatížena šumem polohy, který jinak délku systematicky nadhodnocuje o jednotky procent.
  Pokud se rychlost a posun zásadně rozcházejí, použije se posun.
- Bez rychlosti se sčítá lomená čára mezi polohami po úsecích delších než šum polohy.
- Při stání se nic nepřičítá (drift GPS na semaforu nezvyšuje km).
- Polohy s přesností horší než 35 m, podvržené polohy (mock) a nesmyslné skoky (> 250 km/h) se ignorují.

### Výpadky měření – transparentně

| Výpadek | Kdy | Co se stane |
|---|---|---|
| **Výpadek GPS během jízdy** | > 30 s bez platné polohy (tunel) | Úsek se **nezapočte**; v aplikaci i reportu je uvedena doba a přímá vzdálenost jako informace. |
| **Nezměřený přesun** | nová jízda začne > 500 m od konce předchozí | Zaeviduje se v detailu jízdy (např. telefon byl vypnutý). |
| **Sledování neběželo** | vypnutý telefon, ukončená aplikace | Přesný začátek z vypnutí/systémového záznamu; jinak uvedeno „přesný začátek nelze zjistit“. |
| **Polohové služby vypnuté** | uživatel vypnul polohu | Zaeviduje se od–do; stav je červeně v aplikaci. |
| **Přerušený záznam** | aplikace ukončena během jízdy | Jízda se uzavře posledním změřeným bodem a je tak označena. |

### Pracovní, nebo soukromá? (práce na stavbách)

Opěrná místa jsou **domov** (uložený tlačítkem „Jsem doma“) a **stavby**. Stavbu aplikace pozná sama:
je to místo, kde zaměstnanec v pracovní den (po–pá) stráví mezi 6 a 18 h aspoň 3 hodiny.
Stavby blíž než 5 km od sebe se berou jako jedna (vjezdy, parkoviště na spaní).

| Jízda | Zařazení |
|---|---|
| Domov ↔ stavba (i z krámu u stavby domů) | Pracovní |
| Stavba → jiná stavba (přesun) | Pracovní |
| V okolí jedné stavby do 15 km: krám, oběd, spaní v autě, ráno zpět na stavbu | Soukromá |
| V okolí domova do 15 km (nákupy v Ostravě) | Soukromá |
| Na nové vzdálené místo | Čeká se, zda tam bude celý den pracovat → pak pracovní; jinak dotaz |
| Mimo známá místa | Podle dřívějších odpovědí, jinak dotaz jedním klepnutím |

Když se později ukáže, že místo je stavba, aplikace zpětně přehodnotí jízdy daného měsíce (dokud nevznikl
přehled). Odpovědi zaměstnance se nikdy nemění. Kontrola běží každou hodinu.

### Stání v koloně

Po 4 minutách stání se jízda jen **pozastaví** (GPS se vypne). Rozjede-li se auto do **30 minut** z téhož
místa, pokračuje tatáž jízda. Jízda skončí hned, jen když auto stojí na známém místě (domov, stavba,
dříve navštívené) nebo když řidič s telefonem odejde pěšky.

---

## 6. Ochrana soukromí

- Všechna data (trasy, místa, jízdy) zůstávají **pouze v telefonu** v lokální databázi.
- Zaměstnavatel dostane jen report: **pracovní jízdy** (datum, čas, odkud, kam, km), **nezařazené jízdy
  bez míst** (jen datum, čas, km) a časy výpadků sledování.
- **Soukromé jízdy se v reportu nevyskytují vůbec** – ani jejich počet či kilometry (ověřeno testem).
- Bydliště se i u pracovní jízdy zobrazí jen jako „Bydliště“, bez souřadnic.
- Data se nezálohují do cloudu ani nepřenášejí na jiný telefon (záloha zakázána).
- Podrobné body tras se po ~100 dnech mažou; souhrny jízd zůstávají.
- Aplikace nemá žádnou analytiku, reklamy ani spojení kamkoli kromě vašeho SMTP serveru.

---

## 7. Měsíční report

- **Kdy:** 1. den měsíce v 7:00 místního času (správně i při přechodu na letní čas) za celý předchozí kalendářní měsíc.
  První report pokrývá měsíc instalace od jejího dne.
- **Obsah:** předmět „Pracovní kilometry – listopad 2026 – Jan Novák“; tělo v textové i HTML podobě
  (celkem pracovních km, tabulka jízd, nezařazené jízdy zvlášť, výpadky, metodika) a příloha
  `pracovni-km-2026-11.csv` (středník, desetinná čárka – otevře se přímo v českém Excelu).
  Součty se počítají z přesných hodnot, ne ze zaokrouhlených řádků.
- **Bez internetu:** report se v 7:00 vytvoří a „zmrazí“ ve frontě. Odešle se ihned po obnovení připojení
  (aplikace sleduje síť) a jinak opakovaně s rostoucím odstupem (1, 2, 5, 10, 15, 30, 60 min…).
  Starší neodeslané měsíce se dodají také (až 12 měsíců zpět).
- **Ochrana proti duplicitám:** report za měsíc existuje v databázi nejvýše jednou (jedinečný klíč);
  po potvrzení serverem (250 OK) se již nikdy neodešle znovu; souběžné spouštěče (budík, síť, restart)
  se serializují zámkem; každý pokus nese stejné `Message-ID`.
- **Připomenutí:** poslední den měsíce v 18:00 aplikace upozorní, pokud zbývají nezařazené jízdy.
  Report se vytváří a „zmrazí“ 1. dne v 7:00, pozdější zařazení se do něj už nepromítne.
- **Jízda přes půlnoc 1. dne:** report se odloží do jejího dokončení, aby jízda nechyběla.
- **Chybné heslo / nenastavený e-mail:** report zůstane ve frontě, aplikace upozorní oznámením
  a po opravě nastavení ho okamžitě odešle.

---

## 8. Testování a ověření

### Automatické testy (`app/src/test`, spouští se `./gradlew testDebugUnitTest` i v CI)

68 testů jádra aplikace (výsledky: [`docs/vysledky-testu.txt`](docs/vysledky-testu.txt)):

- **Detekce a měření jízd** – simulované GPS stopy s gaussovským šumem polohy (2–8 m) a rychlosti:
  městská jízda s chůzí k autu, 60 náhodných tras (odchylka s GNSS rychlostí do ±1,5 %, bez rychlosti
  do ±3,5 %), tunel (výpadek se nezapočte a ohlásí), krátký výpadek, chybná poloha (odraz signálu),
  nepřesné polohy, semafor (bez driftu a bez předčasného konce), podzemní garáž, chůze, kolo,
  stojící telefon (úspora baterie), vnitřní prostor bez signálu, falešná detekce, vypnuté GPS.
- **Engine** – učení domova a pracoviště ze dvou týdnů jízd, pravidlo cesty do práce, potvrzení jedním
  klepnutím a naučení trasy, nezměřený přesun mezi jízdami, pád aplikace uprostřed jízdy (obnova),
  vypnutí/zapnutí telefonu, nečisté restarty, vypnuté polohové služby, pojmenování míst.
- **Klasifikace** – všechna pravidla včetně konfliktů a ochrany proti „přenášení“ zařazení přes domov.
- **Report** – obsah, součty, české formátování, CSV, escapování HTML, **ochrana soukromí** (soukromá jízda
  se neobjeví v textu, HTML ani CSV).
- **Plánování a doručení** – termín přesně v 7:00, letní čas, výpadek internetu s opakováním,
  žádná duplicita při 16 souběžných spuštěních, pád během odesílání, chybné heslo, nenastavený e-mail.
- **SMTP** – skutečná TLS komunikace s testovacím serverem: implicitní TLS i STARTTLS, AUTH PLAIN/LOGIN,
  odmítnutí nešifrovaného serveru (heslo nikdy neodejde nešifrovaně), ověření jména serveru v certifikátu,
  chybné heslo, přerušení po odeslání dat, kódování českého předmětu.

### Test interoperability

Report odeslaný klientem aplikace přijal nezávislý SMTP server **aiosmtpd** (s ověřením hesla) přes
implicitní TLS i STARTTLS a standardní MIME parser Pythonu z něj správně přečetl předmět, příjemce,
text, HTML i CSV přílohu s diakritikou.

### Typová kontrola Android kódu

Celá aplikace se překládá proti Android API 35 bez chyb i varování. Sestavení APK oficiálními nástroji
Google proběhne v GitHub Actions (varianta A), kde se spouští i Android Lint.

### Akceptační test na skutečném telefonu (doporučeno před nasazením, ~1 den)

| # | Postup | Očekávaný výsledek |
|---|---|---|
| 1 | Nainstalovat, projít kroky na stavové kartě | Stav „Sledování aktivní“ (zelený), trvalé oznámení na liště |
| 2 | Otevřít ⚙ Nastavení | Předvyplněné jméno Jan Wáclav a informace, kam chodí přehled |
| 3 | Zamknout telefon, jet autem ≥ 2 km, zaparkovat a 5 min počkat | Oznámení „Jízda X km – pracovní, nebo soukromá?“; km odpovídají tachometru (±2 %) |
| 4 | V oznámení klepnout „Pracovní“ | Jízda zařazena, číslo pracovních km vzroste |
| 5 | Projet stejnou trasu ještě 2× a potvrdit | 3. jízda (a další) se zařadí sama |
| 6 | Během jízdy vypnout a zapnout polohu | V detailu jízdy / reportu je výpadek, úsek se nezapočte |
| 7 | Restartovat telefon a odemknout | Sledování se samo obnoví, výpadek je zaevidován |
| 8 | 1. den měsíce před 7:00 zapnout režim letadlo, kolem 7:30 ho vypnout | V aplikaci „Report … čeká na odeslání“; do minuty po obnovení připojení odejde |
| 9 | Po 1. dni měsíce zkontrolovat schránku vyskovepraceandel@gmail.com | Přesně jeden report za předchozí měsíc, bez soukromých jízd |

Neměňte kvůli testu datum v telefonu: report za měsíc se vytváří jen jednou, takže by se odeslal
neúplný a skutečný report 1. dne by už neodešel.

---

## 9. Architektura

```
app/src/main/java/cz/kilometry/
├── core/                 čistý Kotlin bez Androidu – veškerá logika, plně testovaná
│   ├── TripDetector.kt   stavový automat: klid → ověření → záznam → konec; měření, výpadky
│   ├── Engine.kt         orchestrace: ukládání, místa, učení, zařazování, evidence výpadků
│   ├── Places.kt         shlukování míst, odvození domova / pracoviště / ubytování
│   ├── Classifier.kt     pravidla a učení pracovní / soukromá
│   ├── Report.kt         obsah reportu (text, HTML, CSV) s ochranou soukromí
│   ├── Reports.kt        plán (1. den 7:00), fronta, doručení bez duplicit
│   ├── Smtp.kt           vlastní SMTP klient (TLS/STARTTLS, AUTH, MIME) – bez knihoven
│   └── Store.kt, Model.kt, Geo.kt, Format.kt
└── android/              tenká platformní vrstva
    ├── TrackingService.kt  služba na popředí, senzor pohybu, GPS, síť, oznámení
    ├── SqliteStore.kt      lokální databáze (SQLite, WAL)
    ├── Reporting.kt        budíky, odesílání, opakování
    ├── Receivers.kt        start telefonu, vypnutí, budíky, akce z oznámení
    ├── MainActivity.kt     jediná obrazovka
    ├── Dialogs.kt          detail jízdy, místo, nastavení
    └── Settings.kt, Health.kt, Notifications.kt, Ui.kt, App.kt
```

Technologie: Kotlin 2.0, Android Gradle Plugin 8.7, minSdk 26 (Android 8.0), targetSdk 35 (Android 15),
pouze standardní Android API.

---

## 10. Známá omezení

- **Ověření na zařízení:** logika je ověřena automatickými testy a simulacemi; chování konkrétního
  telefonu (senzor pohybu, úspora energie výrobce) je třeba potvrdit akceptačním testem výše.
- **Začátek jízdy:** GPS potřebuje po probuzení obvykle 5–30 s na první polohu; prvních několik desítek
  metrů jízdy se proto nemusí změřit. Neodhaduje se – pokud jde o víc než 500 m, je to v aplikaci vidět
  jako nezměřený přesun.
- **Telefony bez senzoru významného pohybu** používají náhradní detekci akcelerometrem, která může
  začátek jízdy zachytit později (aplikace na to upozorní).
- **Po restartu** se sledování spustí až po prvním odemčení telefonu (šifrované úložiště).
- **Pozdní oprava:** změna zařazení jízdy po odeslání reportu se do již odeslaného reportu nepromítne.
- **Přerušené spojení přesně v okamžiku přijetí zprávy:** pokud server zprávu přijme, ale potvrzení
  nedorazí, aplikace ji pošle znovu se stejným `Message-ID` (spíše dvakrát než vůbec); poštovní systémy
  takové duplicity obvykle sloučí.
- **Microsoft 365** vyžaduje povolené SMTP AUTH; organizace, které ho zakázaly, musí použít jiný účet.
