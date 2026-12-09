# Astra Nautics

Minecraft Forge mod for **Minecraft 1.20.1** (Forge 47.4.0, Java 17).

## Overview

This repository contains a minimal Forge mod skeleton that loads successfully in Minecraft 1.20.1. It is intended as the base for further Astra Nautics development.

- Mod ID: `astranautics`
- Minecraft: `1.20.1`
- Forge: `47.4.0`
- Java: `17`

## Build (local)

Requirements:
- JDK 17
- Gradle 8.1.1 (or generate the wrapper locally)

```bash
gradle wrapper --gradle-version 8.1.1   # if gradle-wrapper.jar is missing
./gradlew clean build
```

The built mod jar will be in `build/libs/`.

## GitHub Actions / Release

This repository includes a GitHub Actions workflow (`.github/workflows/build-release.yml`) that:

1. Builds the mod with Gradle on GitHub Actions
2. Uploads the built jar as a workflow artifact
3. Creates/updates a GitHub Release and attaches the jar using `gh` (GitHub CLI)

The workflow runs on pushes to `main` and can also be triggered manually via `workflow_dispatch`.
