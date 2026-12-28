# Pergamen – lokální EPUB čtečka pro Android

Nativní androidová čtečka EPUB knih napsaná v Kotlinu s pergamenovým podkladem, vysoce kontrastním černým patkovým písmem, listováním kliknutím na okraje displeje a automatickým ukládáním rozečtené pozice.

## Funkce
- **100% lokální a offline** – žádná síťová oprávnění, soubory `.epub` se importují přímo z telefonu a ukládají do lokální knihovny.
- **Pamatuje si pozici v každé knize** – ukládá kapitolu, přesnou stranu i celkový postup v procentech.
- **Pergamenový podklad a čitelné černé písmo** – 3 odstíny papíru (*Pergamen*, *Světlý*, *Sépie*) a plynulá změna velikosti patkového písma.
- **Listování kliknutím na okraje displeje** – levých 30 % = předchozí strana, pravých 30 % = další strana, středních 40 % = menu, obsah a nastavení. Podporuje také gesto přejetí prstem a tlačítka hlasitosti.
- **Obsah knihy (TOC)** – podporuje EPUB 2 (`toc.ncx`) i EPUB 3 (`nav.xhtml`).

## Sestavení APK na GitHubu (GitHub Actions)
1. Vytvoř nový repozitář na GitHubu (může být soukromý i veřejný).
2. Rozbal tento ZIP a nahraj všechny soubory do kořene repozitáře (včetně složky `.github/workflows/build-apk.yml`).
3. Otevři na GitHubu záložku **Actions** – build **Build Pergamen APK** se spustí automaticky (případně klikni na **Run workflow**).
4. Po cca 1–2 minutách klikni na dokončený běh a v sekci **Artifacts** stáhni **`Pergamen-APK`**.
5. Rozbal stažený archiv a nainstaluj `Pergamen.apk` do telefonu.
