# TrashTV Light

Lecteur IPTV pour **Android TV** (pensé pour la télécommande), avec une version **Windows**.

Il se connecte à **votre propre abonnement** (Xtream Codes ou lien M3U). Aucune chaîne, aucun film ni abonnement n'est fourni : à vous d'utiliser une source que vous avez le droit de regarder.

➡️ **[Guide d'utilisation](GUIDE.md)** : télécommande, favoris, mode Kids, replay.

## Fonctions

- Direct avec guide des programmes (EPG), films, séries et replay (si l'abonnement le propose)
- Favoris, « Reprendre », recherche dans les films et séries
- **Mode Kids** : seuls les contenus que vous cochez sont visibles
- Sur Android TV : pause du direct, liste des favoris sur la flèche gauche, numéros de la TNT française à la télécommande

## Android TV

Il faut Android 8.0 ou plus récent. Aucun APK n'est publié ici : compilez-le.

Prérequis : JDK 17 et le SDK Android (API 34). Indiquez l'emplacement du SDK avec la variable `ANDROID_HOME`, ou dans `TrashTVLight/local.properties` (`sdk.dir=...`).

```bash
cd TrashTVLight
./gradlew assembleRelease        # Windows : gradlew.bat assembleRelease
```

L'APK est créé dans `TrashTVLight/app/build/outputs/apk/release/`. Il est signé avec la clé de développement de votre machine : convient pour un usage personnel, pas pour une boutique d'applications.

Installation sur la TV : activez les options pour les développeurs et le débogage réseau, puis :

```bash
adb connect ADRESSE_IP_DE_LA_TV:5555
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Windows

Prérequis : SDK .NET 8.

```powershell
cd TrashTVLightWin
dotnet publish -c Release --self-contained -o publication
.\publication\TrashTVLight.exe
```

La version Windows est en retrait : la liste des favoris sur la flèche gauche, les numéros TNT et le tampon de pause du direct n'existent que sur Android TV.

## Organisation

| Dossier | Contenu |
| --- | --- |
| `TrashTVLight/` | Application Android TV (Kotlin, Compose TV, Media3, Room) |
| `TrashTVLightWin/` | Application Windows (.NET 8, WPF, LibVLC) |
