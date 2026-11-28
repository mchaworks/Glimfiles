# Glimfiles

File manager for Android with a ZArchiver-style feature set and the Glimkey look: iOS 26 inset cards, real Liquid Glass floating bar, Material You colours, Google Sans Rounded.

- Browse, multi-select, copy / cut / paste, rename, delete, new file / folder, properties, sort, hidden files, search
- **Root (su):** Menu > Root access. Protected folders (`/data`, `/system`) are listed and edited through `su`; chmod included
- **Archives:** extract zip, jar, apk, 7z, tar, tar.gz/tgz, tar.bz2, tar.xz, gz, bz2, xz. Create zip and 7z. (RAR not supported)
- Build: push to GitHub, run the Actions workflow, download `glimfiles-apk`. Or `gradle assembleRelease` with JDK 17.
