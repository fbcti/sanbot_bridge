# Sanbot Bridge

Sanbot Bridge is a robot-side Android bridge plus a set of browser clients for remotely operating a Sanbot robot. The Android application exposes robot capabilities through REST and WebSocket APIs; the clients provide ready-to-use consoles for testing those APIs, viewing camera output, and running demonstrations.

The bridge isolates clients from Android and Sanbot OpenSDK details. A client can use the same protocol to control motion, head and arm position, LEDs, facial expressions, sensors, cameras, audio, speech, media, and externally provided modules such as Flow Runner. The bridge also publishes asynchronous events for sensor, motion, camera, audio, and speech activity.

## Project details

This repository is a workspace rather than a single Android Studio project:

```text
Sanbot Bridge/
├── bridge-app/                   Android Studio and Gradle project
│   ├── settings.gradle
│   ├── build.gradle
│   ├── gradlew
│   ├── API_REFERNCE.md           API reference
│   ├── README.md                 Application details
│   ├── app/                      Android application module
│   └── doc                       Doxygen documentation
├── bridge-client/                Browser client files
│   ├── audio-console.html        Audio stream listener
│   ├── camera-console.html       Camera stream and snapshot viewer
│   ├── dashboard-console.html    Compiled robot demonstration dashboard
│   ├── rest-console.html         REST API explorer
│   ├── websocket-console.html    WebSocket request and event explorer
│   └── README.md                 Browser client instructions
└── README.md                     Project overview
```

Open `bridge-app`, not the repository root, as the project in Android Studio. Git still uses the parent `Sanbot Bridge` directory as its repository root. The Android Studio VCS mapping in `bridge-app/.idea/vcs.xml` points to that parent repository.

The `bridge-client` directory contains static HTML and JavaScript tools. They are not Android modules and do not require a Gradle build.


### Android application

The Android application runs directly on the robot and provides the service that accepts REST and WebSocket requests. It includes:

- A robot flavor that binds to the Sanbot OpenSDK.
- An emulator flavor for developing transport, request-routing, and configuration behavior without physical robot hardware.
- A local operator interface for starting the service, viewing status and recent traffic, and changing persisted settings.
- A background service that owns HTTP/WebSocket connectivity and coordinates robot-facing units.
- REST media endpoints and WebSocket request, response, and event routing.

See `README.md` in main project folder for Android Studio setup, vendor SDK requirements, build commands, runtime storage, architecture, and version history.

### Browser clients

The browser clients connect to a running bridge over the network. They cover low-level REST and WebSocket exploration, camera checks, and a simplified demonstration dashboard. Because they are ordinary browser files, they can be opened locally or hosted by a normal static HTTP server. See `README.md` file in `bridge-client` folder for details.

### Protocol

The default REST base URL is `http://<robot-ip>:8088` and the WebSocket endpoint is `ws://<robot-ip>:8088/json`. The default API key is `sanbot-bridge` unless it has been changed in the Android application settings.

The protocol supports info, query, command, and media requests. WebSocket clients authorize with `read`, `module`, or `full` access; only `full` access is exclusive. See `API-REFERENCE.md` file in `bridge-app` folder for all routes, request and response shapes, commands, media operations, and events.

### Getting started

1. Open `bridge-app` in Android Studio.
2. Add the required vendor SDK files described in `README.md` file in `bridge-app` folder.
3. Build and run either the robot or emulator flavor.
4. Confirm that the bridge is reachable at `http://<robot-ip>:8088/status`.
5. Open one of the files in `bridge-client` folder and configure the robot address and API key.

