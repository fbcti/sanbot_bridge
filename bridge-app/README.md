# Android application

This document describes the Android Studio project under `bridge-app`. For the repository-level overview and browser clients, see see [here](../bridge-client/README.md). For request and event details, see [here](../API-REFERENCE.md).

The bridge app is an Android application that turns a Sanbot robot into a network-accessible automation endpoint. Its main purpose is to expose the robot's local capabilities through a stable bridge layer so that external clients can control motion, speech, lighting, sensors, camera features, audio, and selected screen behavior over REST and WebSocket APIs. In practice, the application acts as the robot-side runtime that accepts remote requests, translates them into Sanbot SDK or Android operations, and returns structured results to the caller.

The application is designed to run directly on the robot, but it also includes an emulator-oriented flavor for development in Android Studio. That makes it possible to work on the transport layer, request routing, and configuration behavior without always needing physical robot hardware. The two product flavors share most of the codebase, while the robot flavor binds to the Sanbot SDK and the emulator flavor substitutes that runtime with simulated behavior.

## Purpose and Functionality

SanbotBridge exists to separate remote-control clients from the details of the Sanbot OpenSDK. Instead of requiring every client to understand robot-specific classes and Android service behavior, the application provides a consistent network API. The bridge exposes a primary WebSocket command channel at `/ws` and also serves HTTP endpoints for diagnostics, command routing, and binary media retrieval.

Through that API surface, clients can perform a broad range of operations. They can move the robot base, position the head, drive the arms, control LEDs and the head light, trigger face expressions, configure sensor forwarding, adjust camera behavior, capture still images or snapshots, play or record audio, and invoke text-to-speech. The bridge also publishes events back to connected clients, which allows sensor changes, alarms, and other asynchronous signals to be pushed instead of polled.

The app includes a built-in Android user interface for local operation. The main screen starts the bridge service, displays its current status, and shows a rolling traffic log of recent requests and responses. A separate settings screen lets an operator manage persisted values such as the robot name, HTTP port, API key, selected TTS engine, and feature toggles like speech recognition, face detection, and home alarm detection.

## Building and Running

SanbotBridge is an Android Studio project with a single application module, `:app`. The application package is `com.fbcti.sanbot.bridge`; the emulator flavor adds the `.emulator` suffix so both variants can coexist on the same device. The current application version in `app/build.gradle` is `1.0.006`, represented as `versionCode 1006` and `versionName "1.0.006"`.

### Project configuration

The project uses the included Gradle wrapper and requires an Android SDK configured through `local.properties`. It uses Gradle 7.2 with Android Gradle Plugin 7.1.3. The module is configured with `compileSdkVersion 28`, `minSdkVersion 21`, `targetSdkVersion 23`, and Java 8 source and target compatibility to match the older robot environment.

The manifest requests storage, camera, and Wi-Fi-state permissions, which allow the bridge to persist media, use camera devices, and report connectivity information. The module depends on Android support libraries, Gson, and separately downloaded robot and camera SDK libraries under `app/libs`.

### Vendor SDK dependencies

The proprietary vendor SDK binaries are not included in this repository. Before building the project, create the `app/libs` directory if it does not exist and obtain the following archives from their respective vendors:

- `SanbotOpenSDK_2.0.1.10.aar`: obtain Sanbot OpenSDK version 2.0.1.10 from the [Sanbot/Qihan developer portal](http://www.qihancloud.com/dev/docs/robot.html?lang=en-us), your Sanbot distributor, or Sanbot support.
- `OrbbecOpenNISDK_2.3.0.85.aar`: obtain OpenNI SDK version 2.3.0.85 for Android from the [official Orbbec OpenNI SDK releases](https://github.com/orbbec/OpenNI_SDK/releases) or Orbbec support.

Place both files in `app/libs` without changing their filenames:

```text
app/
  libs/
    SanbotOpenSDK_2.0.1.10.aar
    OrbbecOpenNISDK_2.3.0.85.aar
    openni2.3.jar
```

The build also uses `openni2.3.jar` as a compile-time dependency. An AAR is a ZIP-compatible archive; extract `libs/openni2.3.jar` from `OrbbecOpenNISDK_2.3.0.85.aar` and copy it to `app/libs/openni2.3.jar` as shown above.

Retain and comply with all license and notice files supplied by the vendors. Do not publish or redistribute these binaries unless the applicable vendor license or written vendor permission expressly allows it. The filenames are referenced directly by `app/build.gradle`, so using another SDK version requires updating the corresponding dependency declarations and may require source changes.

### Build variants

Two product flavors are defined under the `runtime` dimension:

- The `robot` flavor sets `EMULATOR_MODE` to `false` and binds to the bundled Sanbot SDK AAR.
- The `emulator` flavor sets `EMULATOR_MODE` to `true`, changes the application id, and appends `-emulator` to the version name.

Release builds currently reuse the debug signing configuration and do not enable code shrinking.

### Build and install

Run the Gradle wrapper from the `bridge-app` Android project directory:

```powershell
.\gradlew.bat --no-daemon app:assembleRobotDebug
.\gradlew.bat --no-daemon app:assembleEmulatorDebug
```

The build includes output naming logic that writes generated APKs below `app/build/outputs/apk/<flavor>/debug/` with human-readable names. The robot build is named `Sanbot Bridge-1.0.006-debug.apk`; the emulator build is named `Sanbot Bridge-1.0.006-emulatorDebug.apk`.

To install and start the robot build on an ADB-connected device, run:

```powershell
.\install-and-start.bat [device-address]
```

If no address is supplied, the script uses `10.30.12.111:5555`. It installs the APK with `adb install -r` and starts `BridgeMainActivity`.

### Runtime configuration and files

At runtime, the application uses a private `config.json` file managed by `BridgeConfig`. Important defaults include port `8088`, API key `sanbot-bridge`, a default robot name of `Sanbot`, Android or bridge-selected speech settings, and structured per-camera, per-sensor, and per-TTS parameter groups. The settings model also stores feature flags for ASR, face detection, and home alarm detection, which affect what the running bridge enables or forwards.

User-accessible media is stored under the external-storage `SanbotBridge` directory:

- `SanbotBridge/audio` contains saved WAV recordings and local playback files.
- `SanbotBridge/images` contains images available to `command:screen:image`.

File paths supplied through the API are relative to their respective directory. Audio paths are canonicalized and checked to prevent escaping their designated directory.

## Architecture

The runtime is centered on `BridgeService`, which is the long-lived background service that owns the bridge lifecycle. It loads configuration, binds to the Sanbot SDK in robot mode, activates emulator behavior in emulator mode, creates the HTTP server, manages REST and WebSocket transports, keeps in-memory traffic logs, and coordinates access to the robot-facing units. It is the operational heart of the application.

`BridgeMainActivity` is the local entry point and operator console. It starts the service when the required permissions are available, keeps the bridge UI visible when appropriate, refreshes status and log output, and provides a host for speech and screen-overlay behaviors that need activity context. The activity can also be started in a hidden mode so the bridge service can come up without showing the normal UI.

`BridgeSettingsActivity` provides the configuration UI. It reads the persisted configuration model, lets the operator edit supported settings, validates user input, and saves the result back to disk. Those settings are stored through `BridgeConfig`, which is responsible for default values, serialization, deserialization, normalization, and structured storage for camera, sensor, and speech parameter blocks.

Request dispatch is handled by `BridgeRequestHandler`. This class is protocol-neutral at the business-logic level: it receives normalized bridge requests and routes them by request type, module, and action. It validates required parameters, separates fixed parameters from flexible ones, and forwards the operation to either the service itself or a more specialized unit.

Below that routing layer, the application is organized into bridge units and support managers. The bridge units wrap either Sanbot SDK functionality or Android-native functionality behind a more uniform application-facing interface. Examples include motion, LED, face, sensor, camera, audio, ASR, and TTS units. Camera-specific manager classes handle Android, Sanbot HD, and Orbbec camera behavior, while transport classes encapsulate HTTP request parsing, WebSocket session handling, JSON responses, media responses, and event broadcasting.

This layered structure gives the app a clear separation of concerns. Activities own local UI concerns, the service owns lifecycle and connectivity concerns, the request handler owns protocol routing and validation, and the units own device-specific behavior. That separation makes the project easier to extend when new modules, commands, or hardware-backed capabilities need to be added.

## Operational Notes

The bridge listens on HTTP port `8088` by default and exposes its primary WebSocket control endpoint at `ws://<robot-ip>:8088/ws`. REST helpers such as `/status` and `/openapi` are available for diagnostics, while command and media routes provide the remote-control surface used by clients. REST `GET` info requests are public except for `info:bridge:config`, which requires the configured API key because its response contains sensitive settings. Other REST requests also require the configured API key. WebSocket sessions request `full`, `module`, or `read` access. Only `full` access is exclusive.

The local UI retains the latest 50 traffic-log entries. Each displayed message is normalized to one line and truncated to 140 characters before the timestamp and optional ellipsis are added. The complete untruncated message is still written to the Android debug log under the `BridgeTraffic` tag.

From a maintenance perspective, the most important thing to understand is that SanbotBridge is not just a UI app. It is a service-oriented integration layer between Android, the Sanbot robot SDK, optional emulator behavior, and remote control clients. Most changes should therefore be evaluated in terms of request routing, unit behavior, configuration persistence, and compatibility across both robot and emulator modes.

## Version history
- **1.1.002 (Dec 2026)**
  - NEW: PING/PONG keep-alive added for WebSocket connection so stale connections are cleaned up
  - NEW: Added bridge events for Android text-to-speech status
  - NEW: `command:audio:play` now accepts `queue` parameter to allow queueing media items to be played 
  - CHANGE: changed main application screen to grapgical status view, traffic log moved to `Dagnostics` screen 
- **1.1.001 (Dec 2026)**
  - NEW: Added audio streaming over WebSocket `/audio` path.
  - CHANGE: Changed payload for `command:info:volume` and `command:audio:volume` messages
  - CHANGE: WebSocket path for commands, responses and events change to `/json`
  - REFACTOR: complete code refactor
- **1.0.007 (Oct 2026)**
  - NEW: External module configuration and management added. New messages are `info:external:modules`, `command:external:start` and `command:external:stop`.
- **1.0.006 (Oct 2026)**
  - CHANGE: `command:robot:turn` now accepts signed angles, and `command:head:turn` and `command:head:nod` accept signed angles for relative motion
  - NEW: External module support is added. This allows applications to control the robot via the bridge application.
  - CHANGE: Script support is removed.
- **1.0.004 (9 Oct 2026)**
  - NEW: A `flush` parameter is added to the Android text-to-speech `say` command to cancel current and queued operations.
  - NEW: A `nowait` parameter is added to robot motion commands to immediately execute the command as in application versions prior to 1.0.003.
- **1.0.003 (5 Oct 2026)**
  - FIXED: The `command:speech:say` command now correctly applies configured text-to-speech values for parameters that are not explicitly specified in the request instead of falling back to default parameters.
  - NEW: Robot motion commands are queued so the command is only executed if previous operations are
    either completed or timed out.
  - CHANGED: The event:robot:wheels event is split: for all statuses not equal to 0 a new event `event:robot:move` is introduced with the status in the event data; for status 0 the event is now `event:robot:stop` without event data.
- **1.0.002 (26 Sep 2026)**
  - ADDED: Video recording (`command:video:record`, `command:video:stop`).
  - ADDED: Listing and removing audio and video recording files (`command:video:list`, `media:video:remove`).
- **1.0.001 (24 Sep 2026)**
  — Initial version.
