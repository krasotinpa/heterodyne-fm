# Heterodyne FM for Toyota Highlander

**English** · [Русский](README.ru.md)

Heterodyne FM is an Android app for listening to FM radio through a USB receiver. It targets the factory head unit in the Chinese-market 2026 Toyota Highlander 2.0T.
In driving mode, you can select stations on the radio screen or use the steering wheel controls. In parking mode, you can organize stations into named collections, change settings and run diagnostics.

**The first release is undergoing acceptance testing** on the factory head unit with the Super Radio USB receiver. On 28 November 2026, the owner tested build `0.1.0+fc0e47e`. They heard FM audio, used the steering wheel controls to seek stations, and confirmed that playback resumed after a call and after navigation prompts.
To complete acceptance, the owner still needs to record audio counters during 30 minutes of continuous playback and confirm a cold boot of the head unit. Four USB disconnect/reconnect cycles also remain. Each cycle starts with the radio playing. [Acceptance checklist and results (#89)](https://github.com/krasotinpa/heterodyne-fm/issues/89)

## Getting started

### For vehicle owners

1. Start with the [in-vehicle test plan (in Russian)](docs/acceptance/test-plan-current-head-unit.md). Get the standard app APK and verify its SHA-256 checksum against the build record.
2. Park the vehicle, apply the parking brake and turn the volume down.
3. Before updating, record your current settings as described in step A1. Install the APK from an SSD, open Heterodyne FM and follow the test plan.

### For Codex contributors

1. Read the [project rules](AGENTS.md) and the [Codex getting started guide](docs/agents/handoff.md). The repository keeps [CLAUDE.md](CLAUDE.md) for compatibility with earlier sessions.
2. Check the issue against the requirements and architecture. Follow the [Codex workflow](docs/agents/codex-implementation.md) through pull request submission. See the [agent guides](docs/agents/) for task-specific instructions.

## Build and test

The project builds on WSL2 with the `Ubuntu` 26.04 LTS distribution. Install JDK 17, Android SDK Platform 35, Android SDK Build Tools 36.0.0 and NDK 28.2.13676358. Set `ANDROID_HOME` to your SDK directory. [Pinned tool versions](gradle/libs.versions.toml) · [Android SDK setup for WSL](docs/agents/android-environment.md)

From the repository root, run the unit tests, check the code with Android Lint and build the debug APK.

```sh
./gradlew test lint assembleDebug
```

Gradle writes the app to `app/build/outputs/apk/debug/app-debug.apk`.
To test the research tools, run the following command with Ubuntu’s system Python 3.14.

```sh
python3 -m unittest discover -s tests/research
```

The [test plan](docs/test-plan.md) lists all local checks for a pull request.

To build a project APK marked `FREE`, set `-Pheterodyne.edition=FREE` explicitly. See the [RuStore, sideload and debug build commands and verification steps](README.ru.md#редакция-apk).

## Hardware and limitations

The tested Desay SV G7PH-23MM head unit runs Android 11 (API 30, `arm64-v8a`). It detected the Super Radio receiver on the USB port used for testing and gave the app access to it. [Head unit test report (G2)](docs/research/g2-probe-report.md)

On the WSL test bench, libusb captured audio from the receiver. On the head unit, Android did not expose the receiver as a system audio input. The app reads audio directly through the kernel’s USB interface (usbfs) and plays it through Android’s `AudioTrack`. [Bench test report (G6a)](docs/research/g6a-report.md) · [Audio design decision](docs/adr/0001-audio-path.md)

The app tunes from 87.5 to 108.0 MHz in 100 kHz steps. When controlling the Super Radio receiver, the app sends only radio commands that the project owner has approved. [Requirements](docs/requirements.md) · [Receiver command catalog](docs/research/command-catalog.md)

## Documentation

Most project guides and test reports are in Russian.

| Topic | Resources |
| --- | --- |
| Project rules and requirements | [Project rules](AGENTS.md), [app requirements](docs/requirements.md), [glossary](CONTEXT.md) |
| Architecture | [App modules](docs/architecture.md), [architecture decision records](docs/adr/) |
| Research and evidence | [Hardware and protocol reports](docs/research/), [measurements](evidence/), [data provenance](evidence/provenance.md) |
| Development and testing | [Implementation plan](docs/plans/implementation-plan.md), [test plan](docs/test-plan.md) |
| Project history | [Research plans for G1–G6a](docs/plans/), [archived project materials](docs/handoff/) |

Heterodyne FM is licensed under [GPL-3.0-or-later](LICENSE).
