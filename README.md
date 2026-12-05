# Hands-On Fishing x Mine and Slash compatibility addon

Target versions:
- Minecraft 1.20.1
- Forge 47.4.29
- Hands-On Fishing 1.1.0
- Mine and Slash 6.4.13
- Java 17

## GitHub Actions build (no local Gradle installation required)

This repository includes `.github/workflows/build.yml`. After pushing the project to GitHub:

1. Open the repository's **Actions** tab.
2. Select **Build mod**.
3. Choose **Run workflow** (or push a commit to `main`/`master`).
4. Open the completed workflow run.
5. Download the `handson-mns-compat` artifact from **Artifacts**. It contains the built mod JAR.

GitHub Actions installs Java 17 and Gradle 8.8 automatically. You do not need to install Gradle on your PC.

## Dependencies included for compilation

The `libs/` folder contains the two dependency JARs used as compile-only references:
- `handson_fishing-forge-1.20.1-1.1.0.jar`
- `Mine_and_Slash-1.20.1-6.4.13.jar`

Keep these files in the repository so GitHub Actions can compile the addon. If the repository is public, check the original mods' redistribution terms first; a private repository avoids publicly redistributing those JARs.

## Local build (optional)

If Gradle is installed, run `gradle --no-daemon clean build` from the project root. The first build needs internet access to download ForgeGradle and Forge dependencies.

## Install

For single-player, place the built addon JAR in the instance's `mods` folder alongside Hands-On Fishing and Mine and Slash. For multiplayer, install it on both client and server.

## Validation status

The project has not yet been compiled by GitHub Actions or tested in a live Minecraft instance. A successful CI build confirms compilation only; it does not prove that the in-game progression hooks work as intended. Test on a copied world first. Confirm both Fishing profession XP and the native Mine and Slash fishing-tool level/tooltip progression after a successful catch. If the workflow fails, share the failed job log so the compile errors can be corrected.
