# API reference

This document is the complete reference for the REST and WebSocket API implemented by the Android bridge. For the repository overview and browser clients, see [here](../README.md). For the Android application implementation and build instructions, see [here](README.md).

## Overview

- REST base URL: `http://<robot-ip>:8088`
- Control WebSocket endpoint: `ws://<robot-ip>:8088/json`
- Info routes: `GET /v1/info/<module>/<action>`
- Query routes: `POST /v1/query/<module>/<action>`
- Command routes: `POST /v1/command/<module>/<action>`
- Media routes: `GET /v1/media/<module>/<action>`
- WebSocket requests contain `id`, `type`, `module`, `action`, and optional `data`.
- Supported request types are `info`, `query`, `command`, and `media`.
- REST `GET` info requests are public except for `info:bridge:config`. That request and all other REST requests require the configured API key in the `X-API-Key` header or `api_key` query parameter.
- REST `POST` requests accept a direct data object or an envelope containing an optional `id` and nested `data` object.
- REST media endpoints return binary data. Successful media requests on `/json` return a JSON metadata frame followed by one binary frame. Live audio uses the dedicated `/audio` WebSocket.

## Audio WebSocket

Connect to `ws://<robot-ip>:8088/audio` and send this text message as the first frame, within five seconds of connecting. Use the configured Bridge API key.

```json
{"type":"command","module":"audio","action":"open","data":{"key":"<api-key>","format":{"sampleRate":48000,"channels":2}}}
```

The optional `data.format` object requests the speaker format. Its fields default independently to 8000 Hz and one channel. The Bridge accepts integer speaker rates from 8000 through 48000 Hz and one or two channels, subject to Android playback support. The microphone always sends 8000 Hz mono. A successful open returns both accepted formats:

```json
{
  "type": "audio-start",
  "headerBytes": 12,
  "microphone": {"format":"pcm_s16le","sampleRate":8000,"channels":1,"bitsPerSample":16},
  "speaker": {"format":"pcm_s16le","sampleRate":48000,"channels":2,"bitsPerSample":16}
}
```

Each binary message begins with a 32-bit unsigned sequence number and a 64-bit Unix timestamp in milliseconds, both in network byte order. The remaining bytes contain whole frames of signed 16-bit little-endian PCM. Stereo samples are interleaved left, right. Client-to-robot frames can contain up to 4096 bytes including the header. Use sequence gaps to detect dropped microphone chunks.

Close the socket to stop the session. The Bridge may send an `audio-stop` response with a reason such as `audio_open_required`, `unauthorized`, `invalid_audio_format`, `audio_unavailable`, or `audio_stopped`. Up to four clients can listen simultaneously. The first client to send PCM while output is enabled owns live speaker playback until it disconnects, playback stops, or the mode disables output. PCM from other clients is ignored while the speaker has an owner.

Use `command:audio:mode` to control live microphone delivery. Modes `in` and `inout` deliver audio. Modes `out` and `none` pause delivery while listener connections stay open.

## WebSocket authorization model

Clients on `/json` authorize with `bridge:authorize`. The authorization `level` controls what the client may do: `read` permits non-command traffic, `module` permits commands only for the module named by `uses`, and `full` permits commands for every module. Only one active client may hold `full` access; `read` and `module` access are not exclusive.

The `provides` and `uses` fields have separate meanings. `provides` registers an external module implemented by the client, making that connection the destination for requests to the module and the only connection allowed to publish its responses and events. Only one active connection ma provide a given module. `uses` grants module-scoped command access without registering the client as a provider, so multiple clients may use the same module.

Client-provided external modules may define their own requests and events. When Bridge forwards a request to a registered module, it supplies a correlation ID for the module to echo in its reply.

An external module's response must include `type: "response"`, the forwarded `id`, a nonblank
`module` and `action`, an integer `code`, and a string `message`. The `data` field is optional.
Bridge accepts the reply from the expected WebSocket session only when its module matches the pending
request. The final reply uses the original caller's ID and the action supplied by the module. Bridge
ignores incomplete replies and keeps waiting for a valid response until the request times out.

When `full` access is unavailable, Bridge falls back to `module` access. An explicit `uses` value is used as its scope; otherwise the provided module is used. The `provides` registration is retained during this fallback. If neither `uses` nor `provides` is present, Bridge falls back to `read`.

## WebSocket session flow

1. Connect to the WebSocket endpoint.
2. Send `bridge:authorize` within 60 seconds of connecting. Use `type: "command"` and include `key`, `client`, and `level` in `data`. A client that provides an external module includes `provides`. A module-limited consumer includes `uses`. The bridge ignores other requests while waiting for authorization. It closes the connection if the deadline expires or the authorization request fails. An invalid authorization request receives close code `1008`.
3. Request `full` for unrestricted command access, `module` for commands limited to the module named by `uses`, or `read` for non-command access.
4. The `client` field is required identity metadata. The optional `provides` field registers the external module implemented by that connection. Internal Bridge module names and names provided by another active connection are rejected. The optional `uses` field specifies a command-access scope and does not register a provider.
5. Only one connection may hold `full` access. `read` and module-specific levels are not exclusive.
6. If `full` is occupied, the request falls back to `module` using `uses`, or `provides` when `uses` is absent. It falls back to `read` when neither field is present. Provider registration is retained during fallback.
7. Info, query, media, responses, and events remain available to every authorized connection as permitted by the service.

Authorization request:

```json
{
  "id": "auth-1",
  "type": "command",
  "module": "bridge",
  "action": "authorize",
  "data": {
    "key": "sanbot-bridge",
    "client": "external-client",
    "level": "full",
    "provides": "custom"
  }
}
```

The successful response message is the effective granted level. Its `data` object echoes `client` and `level`, plus effective `provides` and `uses` values when present. The API key is validated before any access is granted. Module access allows commands only in the module identified by `uses`. Full access allows every Bridge command. Bridge routes requests for a registered external module to the connection that provided it.

The Bridge checks authorized `/json` sessions every 20 seconds with a WebSocket Ping. A client must return a Pong with the same payload within five seconds. The Bridge also probes the current full-access holder when another valid client requests full access, so that request can take over if the old session has gone stale. Checks are deferred while the Bridge is handling a request on the session being checked.

Once registered, an external module name remains known until Bridge restarts. If its provider sconnects, subsequent requests still use outbound routing and return a client-unavailable error instead of being handled as an unknown internal request. Another client may reconnect and provide the same module after the previous provider is no longer active.

Example authorization response:

```json
{
  "id": "auth-1",
  "type": "response",
  "module": "bridge",
  "action": "authorize",
  "code": 200,
  "message": "full",
  "data": {
    "client": "external-client",
    "level": "full",
    "provides": "custom"
  }
}
```

## Request shapes

```json
{
  "id": "req-1",
  "type": "command",
  "module": "speech",
  "action": "say",
  "data": {
    "text": "Hello"
  }
}
```

```json
{
  "id": "req-2",
  "type": "media",
  "module": "camera",
  "action": "snapshot",
  "data": {
    "camera": "orbbec-color"
  }
}
```

## Response shape

```json
{
  "id": "req-1",
  "type": "response",
  "module": "speech",
  "action": "say",
  "code": 200,
  "message": "robot request succeeded",
  "data": {
    "errorCode": "OK",
    "description": "speech started",
    "result": true
  }
}
```

Response codes use HTTP-like values: `200` for success, `400` for malformed input, `401` for missing or invalid authentication, `403` for insufficient WebSocket authorization, `404` for an unsupported route, `406` for invalid command data, `500` for internal failures, and `503` when requested data or a service is temporarily unavailable.

## Info requests

Info requests are synchronous; the result object contains the actual response data.

### OpenAPI document

`GET http://<robot-ip>:8088/openapi` returns a Swagger/OpenAPI 2.0 document describing the REST
interface. The document is returned directly as the JSON root for import into tools such as SoapUI.

### info:bridge:status
Requests the robot to return the status for one or more bridge units. The payload for this request is
```json
{
  "unit" (optional): bridge unit name or array of bridge unit names
}
```
Supported values of `unit` are:
  - `bridge`
  - `system`
  - `motion`
  - `led`
  - `face`
  - `sensor`
  - `camera`
  - `audio`
  - `tts`
  - `asr`
  - `external`

If one or more units are specified, only status information for those units is returned. If no unit is specified, status information for all units is returned. Unit names are trimmed and converted to lowercase. Invalid entries are ignored.

#### Example
To retrieve the status of the `motion` and `led` units add the following request data to the payload
```json
{
  "unit": [ "motion", "led" ]
}
```
The response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "motionUnit": {
      "status": "started",
      "wheels": "idle",
      "charging": false,
      "wandering": false,
      "following": false,
      "duckrunning": false
    },
    "ledUnit": {
      "status": "started"
    }
  }
}
```

### info:bridge:config
Requests the robot to return the bridge configuration data. The payload for this request is empty.

Unlike other REST info requests, this request requires the configured API key because its response contains sensitive settings. Authorized WebSocket sessions may request it normally.

#### Example
An example of the response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "apiKey": "sanbot-bridge",
    "cameraName": "sanbot",
    "cameras": {
      "cameras": {
        "android": {
          "cameraName": "android",
          "cameraParams": {},
          "sensorParams": {}
        },
        "orbbec": {
          "cameraName": "orbbec",
          "cameraParams": {},
          "sensorParams": {
            "color": {},
            "depth": {},
            "ir": {}
          }
        },
        "sanbot": {
          "cameraName": "sanbot",
          "cameraParams": {},
          "sensorParams": {}
        }
      }
    },
    "enableAlarmDetection": true,
    "enableAsr": false,
    "enableFaceDetection": true,
    "httpPort": 8088,
    "robotName": "Sanbot",
    "sensorParams": {
      "params": {
        "touch": {
          "enable": false
        },
        "obstacle": {
          "enable": false
        },
        "pir": {
          "enable": false
        },
        "infrared": {
          "enable": false
        },
        "voicelocate": {
          "enable": false
        },
        "orientation": {
          "enable": false
        },
        "pocsensors": {
          "enable": false
        }
      }
    },
    "ttsName": "android",
    "ttsParams": {
      "params": {
        "android": {
          "engine": "",
          "language": "en-US",
          "voice": "",
          "speed": 100,
          "pitch": 100
        },
        "sanbot": {
          "engine": "",
          "language": "en-US",
          "voice": "",
          "speed": 100,
          "pitch": 100
        }
      }
    }
  }
}
```

### info:sensor:orientation
Requests the robot to return cached orientation data. The payload for this request is empty. The returned data contains the yaw, pitch, and roll that describe the robot's orientation in three-dimensional space.

Example
An example of the response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "timestamp": 1789971584,
    "yaw": 85,
    "pitch": 0.1,
    "roll": 0,
    "sensitivity": 90
  }
}
```

### info:sensor:infrared
Requests the robot to return aggregated infrared sensor data. The payload for this request is empty. For each of the seventeen infrared sensors that fired during the configured reporting interval, the returned data contains the sample count, last value, average, minimum, maximum, strength, and timestamps.

#### Example
An example of the response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "timestamp": 1789977621,
    "sensorsFired": "3,4",
    "sensorData": [
      {
        "sensor": 3,
        "count": 5,
        "last": 25,
        "average": 25,
        "min": 25,
        "max": 25,
        "strength": 0.65,
        "firstTimestamp": 1789977618,
        "lastTimestamp": 1789977619
      },
      {
        "sensor": 4,
        "count": 5,
        "last": 29,
        "average": 28.6,
        "min": 28,
        "max": 29,
        "strength": 0.6,
        "firstTimestamp": 1789977618,
        "lastTimestamp": 1789977619
      }
    ],
    "sensitivity": 90,
    "updateInterval": 1000,
    "strongest": {
      "sensorId": 3,
      "strength": 0.65
    },
    "direction": {
      "x": -0.8539999999999999,
      "y": 0.05,
      "label": "lower_left"
    }
  }
}
```
### info:camera:features
Requests the robot to return a list of features supported by the specified camera. The payload for this request is
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"]
}
```
The `camera` property is optional. If it is omitted, features for the currently selected camera are returned. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras.

#### Example
To retrieve the features of the `sanbot` camera, add the following request data to the payload:
```json
{
  "camera":  "sanbot"
}
```
The response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "cameraName": "sanbot",
    "cameraAlias": "head",
    "liveCaptureModes": [
      "yuv (640x480, YUV encoding)",
      "rgb (640x480, RGB encoding)"
    ],
    "stillCaptureModes": [
      "yuv (1280x720, YUV encoding)",
      "rgb (1280x720, RGB encoding)"
    ]
  }
}
```

### info:audio:volume
Requests the robot to return the volume for one or more Android audio channels. The payload for this request is:
```json
{
  "channels": (optional) list of channels for which to return volume
}
```
Supported "system", "music", "alarm", "notification" and "tts", unsupported channels are ignored. If no valid channels are specified the volume for all channels is returned. The returned data contains the audio volumes as a percentage of the maximum volume.

#### Example
To retrieve the volume of the `music` and `tts` channels add the following request data to the payload
```json
{
  "channels": "music,tts"
}
```
The response data for this request is
```
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "music": 58,
    "tts": 81
  }
}
```

### info:speech:features
Requests the robot to return a list of features supported by the active speech platform(s). The payload for this request is empty. The returned data contains both the features provided by either the Sanbot or native Android text-to-speech platform, and the features provided by the Sanbot speech recognition platform.

#### Example
An example of the response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "tts": {
      "platform": "Android",
      "languages": [
        "en-GB",
        "en-US",
        "nl-NL",
        "de-DE",
        ...
      ],
      "engines": [
        {
          "defaultLanguage": "en_US",
          "voices": {
            "en_GB-locale": {
              "locale": "en_GB",
              "quality": 500,
              "latency": 400,
              "networkConnectionRequired": true
            },
            "nl_NL-locale": {
              "locale": "nl_NL",
              "quality": 500,
              "latency": 400,
              "networkConnectionRequired": true
            },
            ...
          }
        }
      ],
      "defaultEngine": "com.google.android.tts"
    },
    "asr": {
      "platform": "Sanbot",
      "enabled": false
    }
  }
}
```


### info:speech:status
Requests the robot to return the status of the speech platform. The payload for this request is empty.

This request is an alias for `info:bridge:status` with both the text-to-speech and speech-recognition units selected.

### info:battery:status
Requests the robot to return the battery status. The payload for this request is empty.

#### Example
An example of the response data for this request is
```json
{
  "errorCode": "SUCCESS",
  "description": "operation_success",
  "result": {
    "batteryStatus": {
      "value": 2,
      "status": "charge_pile"
    },
    "batteryLevel": 86
  }
}
```

### info:external:modules
Requests the Bridge to return the configured external modules and their current status. The payload
for this request is empty.

The result is keyed by the provided module name. Each module includes its `autoStart` setting and
current observed status. A module is only reported as connected after its client has connected,
authorized, and registered that provided module with Bridge.

## Query requests

Query requests are asynchronous, the result object only specifies if the query was successfully submitted, not the actual response data.


### query:led:whitelight
Requests the robot to query the status of the white light in the robot head. The payload for this request is
```json
{
  "refid": (optional) reference id for the asynchronous query result
}
```
If `refid` is not specified the request id will be used as reference id.

An `event:led:whitelight` event published as a result of this request contains the white-light status.

## Command requests
Command requests instruct the robot to move, control hardware, speak, listen, or perform another action.

### command:robot:move
Instructs the robot to move in the specified direction. The payload for this request is:
```json
{
  "direction": (mandatory) direction in which to move,
  "duration": (optional) duration in units of 100ms, default 0,
  "speed": (optional) speed in range [1..10], default 5,
  "nowait": (optional) one of [true, false]; see below
}
```
Supported values of `direction` are
  - `forward` - moves the robot forward
  - `backward` - move the robot backward
  - `left` - move the robot left (without turning)
  - `right` - move the robot right (without turning)
  - `left_forward` - turn 45 degrees left and move forward
  - `right_forward` - turn 45 degrees right and move forward
  - `left_backward` - turn 135 degrees left and move backward
  - `right_backward` - turn 135 degrees right and move backward
  - `left_turn` - turn left (counter-clockwise).
  - `right_turn` - turn right (clockwise)
  - `left_circle` - circle left (counter-clockwise)
  - `right_circle` - circle right (clockwise)
  - `stop_turn` - stop turning
  - `stop` - stop all movement
  - `reset` - reset wheel motion

If `duration` is equal to 0 motion continues until explicitly stopped by a stop request. By default, the command is only executed if the previous requested motion operation has completed. If `nowait` is `true`, the command is executed immediately, interrupting the current operation.

### command:robot:walk
Instructs the robot to move the specified distance forward or to stop moving forward. The payload for this request is
```json
{
  "distance": (mandatory) distance in centimeters,
  "speed": (optional) speed in range [1..10], default 5,
  "nowait": (optional) one of [true, false]; see below
}
```
By default, the command is only executed if the previous requested motion operation has completed. If `nowait` is `true`, the command is executed immediately, interrupting the current operation.

### command:robot:turn
Instructs the robot to turn left or right by the specified angle. The payload for this request is
```json
{
  "angle": (mandatory) signed relative angle in degrees in range [-360..360],
  "speed": (optional) speed in range [1..10], default 5,
  "nowait": (optional) one of [true, false]; see below
}
```
Negative angles turn the robot left (counter-clockwise) and positive angles turn the robot right (clockwise). An angle of 0 does not rotate the robot. Use `command:robot:stop` to stop an active movement.

By default, the command is only executed if the previous requested motion operation has completed. If `nowait` is `true`, the command is executed immediately, interrupting the current operation.

### command:robot:modular
Instructs the robot to start or stop one of the modular motion modes. The payload for this request is:
```json

{
  "mode": (mandatory) one of ["wander", "follow", "duckrun"],
  "action": (mandatory) one of ["start", "stop"],
  "info": (optional) additional modular mode info
}
```
The role of the `info` property is unknown.

### command:robot:stop
Instructs the robot to stop moving. The payload for this request is empty.

### command:robot:reset
Instructs the robot to reset. The payload for this request is empty.

### command:robot:test
Instructs the robot to execute a test function (for development and testing only). The payload for this request is:
```json
{
  "func": (mandatory) bridge service test method name,
  "param1": (optional) first string parameter,
  ...
  "param9": (optional) ninth string parameter
}
```

### command:head:move
Instructs the robot to move the head in the specified direction. The payload for this request is:
```json
{
  "direction": (mandatory) direction in which to move,
  "angle": (mandatory for absolute movement, optional for relative movement) absolute or relative angle
}
```
Supported values of `direction` are
  - `horizontal`
  - `vertical`
  - `left`
  - `right`
  - `up`
  - `down`
  - `left_up`
  - `right_up`
  - `left_down`
  - `right_down`

If `direction` is either `horizontal` or `vertical` motion is absolute, i.e. the head is moved *to* the specified angle. Absolute motion uses centered coordinates in range [-90..90] for the horizontal orientation, and in range [-13..10] for the vertical orientation of the head. For all other values of `direction` motion is relative, i.e. the head is moved *by* the specified angle relative to the current orientation. For relative horizontal motion the angle must be in range [0..180], for relative vertical and diagonal movement the angle must be in range [0..25]. If `angle` is not specified for a cardinal relative direction, the head moves in that direction until it reaches the extreme horizontal or vertical orientation.
### command:head:turn
Instructs the robot to turn the head (horizontal move). The payload for the request is
```json
{
  "mode": (mandatory) one of ["absolute", "relative"],
  "angle": (mandatory) signed absolute or relative angle
}
```
In `absolute` mode the head is moved *to* the specified horizontal angle using centered coordinates in range [-90..90]. In `relative` mode the head is moved *by* the specified angle in range [-180..180]. Negative angles move the head left and positive angles move the head right. Alternatively, relative angles may use the range [0..360]; values above 180 are interpreted as the equivalent negative angle (`181` becomes `-179`, and `360` becomes `0`).

### command:head:nod
Instructs the robot to nod the head (vertical move). The payload for this request is
```json
{
  "mode": (mandatory) one of ["absolute", "relative"],
  "angle": (mandatory) signed absolute or relative angle
}
```
In `absolute` mode the head is moved *to* the specified vertical angle using centered coordinates in range [-13..10]. In `relative` mode the head is moved *by* the specified angle in range [-25..25]. Negative angles move the head down and positive angles move the head up.

### command:head:location
Instructs the robot to move the head to the absolute location. The payload for this request is
```json
{
  "hangle": (mandatory) absolute horizontal angle,
  "vangle": (mandatory) absolute vertical angle,
  "lock": (mandatory) lock mode, one of ["none", "horizontal", "vertical", "both"], default "none"
}
```
The location is specified by centered coordinates. Horizontal angles are in range [-90..90], vertical angles in range [-13..10].

### command:head:stop
Instructs the robot to stop moving the head. The payload for this request is empty.

### command:head:reset
Instructs the robot to move the head to its default position. The payload for this request is empty.

### command:head:center
Instructs the robot to lock the head in the central position. The payload for this request is empty.

### command:head:whitelight
Instructs the robot to switch the white light in the head on or off or set its brightness. The payload for this request is:
```json
{
  "on": (optional) flag specifying if light is switched on or off, one of [true, false],
  "brightness": (optional) 1 (least bright), 2 or 3 (most bright)
}
```

### command:head:led
Instructs the robot to control the LEDs in the robot head. The payload for this request is:
```json
{
  "side": (mandatory) one of ["left", "right"],
  "color": (mandatory) either "off", or one of ["white", "red", "green", "pink", "purple", "blue", "yellow"],
  "flicker": (optional) flicker delay time in units of 100ms, 0 to disable flicker mode,
  "random": (optional) number of colors in random mode, 0 to disable random mode
}
```

### command:arms:move
Instructs the robot to move one or both arms. The payload for this request is:
```json
{
  "side": (optional) one of ["left", "right", "both"],
  "direction": (optional) one of ["up", "down"],
  "angle": (optional) absolute or relative angle in range [0..270],
  "speed": (optional) speed in range [1..8], default 5
}
```
If `side` is not specified, both arms will move. If `angle` is not specified, `direction` is mandatory and one or both arms are moved in that direction until the extreme position is reached. If `angle` is specified but `direction` is not specified motion is absolute, i.e. the arm(s) move  *to* the specified angle. If both `angle` and `direction` are specified, the arm(s) move *by* the specified angle relative to the current position. Angles must be in the range [0..270], with 0 represents the arms pointing up, and 270 the arms pointing backwards.

### command:arms:stop
Instructs the robot to stop moving the arm(s). The payload for this request is
```json
{
  "side": (optional) one of ["left", "right", "both"]
}
```
If `side` is not specified both arms will stop moving.

### command:arms:reset
Instructs the robot to reset one or both arms to the default position. The payload for this request is
```json
{
  "side": (optional) one of ["left", "right", "both"],
  "speed": (optional) speed [1..8], default 5
}
```
If `side` is not specified both arms will be reset to the default position.

### command:arms:led
Instructs the robot to control the LEDs in the robot arms. The payload for this request is:
```json
{
  "side": (mandatory) one of ["left", "right"],
  "color": (mandatory) either "off", or one of ["white", "red", "green", "pink", "purple", "blue", "yellow"],
  "flicker": (optional) flicker delay time in units of 100ms, 0 to disable flicker mode,
  "random": (optional) number of colors in random mode, 0 to disable random mode
}
```

### command:led:set
Instructs the robot to control one or more LEDs. The payload for this request is:
```json
{
  "part": (mandatory) one of ["whitelight", "base", "left_head", "right_head", "left_arm", "right_arm", "all"],
  "on": (optional) flag specifying if light is switched on or off, one of [true, false],
  "brightness": (optional) 1 (least bright), 2 or 3 (most bright),
  "color": (optional) either "off", or one of ["white", "red", "green", "pink", "purple", "blue", "yellow"],
  "flicker": (optional) flicker delay time in units of 100ms, 0 to disable flicker mode,
  "random": (optional) number of colors in random mode, 0 to disable random mode
}
```
The `on` and `brightness` properties are only relevant if `part` equals `whitelight`. The `color`, `flicker` and `random` properties are only relevant for the other `part` values.

### command:face:emotion
Instructs the robot to set the face emotion. The payload for this request is:
```json
{
  "emotion": (optional) emotion to display,
  "duration": (optional) duration of emotion in seconds,
  "refresh": (optional) refresh timer for emotion update
}
```

Supported values for `emotion` are
  - `angry`
  - `cry`
  - `excitement`
  - `faint`
  - `goodbye`
  - `grievance`
  - `kiss`
  - `laugher`
  - `normal`
  - `picknose`
  - `prise`
  - `question`
  - `shy`
  - `sleep`
  - `smile`
  - `snicker`
  - `speak`
  - `surprise`
  - `sweat`
  - `whistle`

If `emotion` is not specified the default emotion is set.  If no `duration` is specified or `duration` is equal to 0, the emotion will fall back to its default value after about ten seconds. If `duration` is specified and larger than 0, the emotion will be refreshed every `refresh` seconds to make the emotion persistent for the specified duration. The refresh time must be no longer than 30 seconds, if not specified it is set to 4 seconds.
### command:sensor:config
Instructs the robot to start or stop receiving events from one or more sensors. The payload for this request is:
```json
{
  "reset": (optional) reset parameters to default values, one of [true, false],
  "reload": (optional) reload parameters from configuration file, one of [true, false],
  "save": (optional) save updated parameters, one of [true, false],
  "all": one of [true, false] or { "enable: true/false, ... },
  "touch": one of [true, false] or { "enable: true/false },
  "orientation": one of [true, false] or { "enable": true/false, ... },
  "obstacle": one of [true, false] or { "enable: true/false },
  "pir": one of [true, false] or { "enable: true/false },
  "infrared": one of [true, false] or { "enable: true/false, ... },
  "voicelocate": one of [true, false] or { "enable: true/false },
}
```
If `reset` or `reload` is `true`, all sensor settings are reset to their defaults or reloaded from the configuration file, and the remaining sensor properties are ignored. `reset` takes precedence over `reload`. Otherwise, the specified parameters are passed to the sensor unit. If `save` is `true`, the updated settings are written to the configuration file; otherwise they remain active only until they are changed again or the bridge service restarts.

For each sensor or group of sensors, the parameter value can be a scalar value representing the enabled/disabled state, or a JSON object that contains an optional `enable` property that specifies the enabled/disabled state plus additional sensor-specific parameters. The scalar enabled/disabled state can be a boolean (`true`/`false`), number (1/0) or string ("true"/"false", "1"/"0", "enable"/"disable" or "enabled"/"disabled"). Sensor parameters are passed to the sensor unit as a Java `Map` instance that itself contains a `Map` instance for each sensor for which parameters are to be set. If the request payload contains a scalar enabled/disabled state the map for the sensor or group of sensors just contains the `enable` parameter, with the scalar enable/disable state converted to an actual boolean. If the request payload contains a JSON object value, the properties in that JSON object are copied to the map for that sensor or group of sensors. If the JSON object includes the `enable` property, the value is replaced by the matching boolean value.

### command:camera:config
Instructs the robot to update configuration parameters for the specified camera. The payload for this request is:
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"],
  "active": (optional) make specified camera the active camera, one of [true, false],
  "reset": (optional) reset all parameters to default values, one of [true, false],
  "reload": (optional) reload all parameters from configuration file, one of [true, false],
  "save": (optional) save updated parameters, one of [true, false],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
    ...
}
```
The `camera` property is optional; if omitted, the configured default camera is used. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras. If `active` is `true`, the selected camera becomes the active camera. If `reset` or `reload` is `true`, camera parameters are reset to defaults or reloaded from the configuration file. Otherwise, the flexible parameters update the active camera settings. If `save` is `true`, the resulting settings are persisted; otherwise they remain active until changed again or the bridge service restarts.

### command:camera:reset
Instructs the robot to reset the specified camera. The payload for this request is
```json
{

  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"]
}
```
If `camera` is omitted, the configured default camera is reset. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras.

### command:camera:snapshot
Instructs the camera to capture a snapshot image as Base64-encoded data. The payload for this request is
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
    ...
}
```
If `camera` is omitted, the configured default camera is used. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras. A camera name may include a sensor suffix separated by a dash. The Orbbec camera supports `color`, `ir`, and `depth`; for example, `orbbec-ir` selects its infrared sensor.

The camera unit is responsible for updating the active camera parameters with the supplied flexible parameter values. The parameters will be semi-persistent and only remain active until they are updated again or the bridge service is restarted.

### command:camera:picture
Instructs the camera to capture a still image as Base64-encoded data. The payload for this request is
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
    ...
}
```
If `camera` is omitted, the configured default camera is used. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras. A camera name may include a sensor suffix separated by a dash. The Orbbec camera supports `color`, `ir`, and `depth`; for example, `orbbec-ir` selects its infrared sensor.

The camera unit is responsible for updating the active camera parameters with the supplied flexible parameter values. The parameters will be semi-persistent and only remain active until they are updated again or the bridge service is restarted.


### command:camera:face
Instructs the robot to return a cached face image as Base64-encoded data. The payload for this request is
```json
{
  "index": (optional) last-in, first-out index of image to retrieve, default 0,
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```
The Sanbot camera unit is responsible for updating the active camera parameters with the supplied flexible parameter values. The parameters will be semi-persistent and only remain active until they are updated again or the bridge service is restarted.

### command:audio:volume

Mutes or unmutes one or more volume-controlled output channels. For example:
```json
{
  "<channel1>": volume,
  "<channel2>": volume,
  ...
}
```
Supported channels are `system`, `music`, `alarm`, `notification` and `tts`, unsupported channels are ignored. The volume is bound to the interval from 0 to 100. The payload must contain at least one valid channel to set the volume for. 

### command:audio:mute

Instructs the robot to set the volume for one or more audio chanels. The payload for this request is

```json
{
  "music": true,
  "tts": false
}
```
Supported channels are `system`, `music`, `alarm`, `notification`, and `tts`. Use `true` to mute and `false` to unmute. Unsupported channels are ignored. If no valid entry remains, the Bridge returns `406`.

### command:audio:mode

Sets the Bridge-wide audio mode. Send `{"mode":"in"}` as the request data, or as the JSON body of `POST /v1/command/audio/mode`.

| Mode | Live microphone | Speaker playback and TTS |
| --- | --- | --- |
| `none` | Paused | Disabled |
| `in` | Enabled | Disabled |
| `out` | Paused | Enabled |
| `inout` | Enabled | Enabled |

The Bridge starts in `inout`. A successful response includes the applied mode in `data.result.mode`. A missing or invalid mode returns `400`. Disabling output stops current playback and requests cancellation of TTS. Existing audio WebSockets stay open when a mode pauses microphone delivery.

### command:audio:play
Plays or queues audio from a URL or a local audio file. For example
```json
{
  "channel": "music",
  "filename": "example.wav",
  "queue": true
}
```
Supported channels are `system`, `music`, `alarm`, `notification`, and `tts`. Use `true` to mute and `false` to unmute. Unsupported channels are ignored. If no valid entry remains, the Bridge returns `406`.

Specify an HTTP(S) `url` or a `filename` relative to `SanbotBridge/audio`. If both are present, `url` takes precedence. The optional `channel` defaults to `music`. Supported channels are `system`, `music`, `alarm`, `notification`, and `tts`.

Set `queue` to `true` to append the item to the playback queue. An idle player starts preparing it immediately. Otherwise items play in the order received, and the player skips failed items. Set `queue` to `false` or omit it to interrupt the current item, clear the queue, and start playing the requested item.

The response includes the item's playback ID and its initial `position`: `0` means preparation started immediately, `1` is the first waiting item, `2` is the second, and so on. Playback events use the same ID and report the playback status.

### command:audio:record
Instructs the robot to start recording audio. The payload for this request is
```json
{
  "duration": (optional) maximum recording duration in seconds,
  "save": (optional) one of [true, false, "filename"], default false
}
```
If `duration` is 0 or not specified the default value defined in the audio unit is applied. If `save` is `true`, the audio data will be saved to a file with a name constructed from the current date and time. If `save` has a string value that value is used as the filename. Specifying the file extension is optional, if not present a `wav` extension is added.

### command:audio:stop
Stops audio playback and recording and clears any queued media. Disabling audio output also clears the media queue. The payload for this request is empty.

### command:audio:list
Instructs the robot to a list of available audio recordings.

### media:audio:remove
Instructs the robot to remove one or more audio recordings. The payload for this request is
```json
{
  "filename": (mandatory) "filename", or "all" to remove all audio recordings
}
```
Specifying the file extension is optional, if not present a `wav` extension is added.

### command:video:record
Instructs the robot to start recording video. The payload for this request is
```json
{
  "duration": (optional) maximum recording duration in seconds,
  "filename": (optional) name of video file to create, default current date and time
}
```
If `duration` is 0 or not specified the default value defined in the video unit is applied. If `filename` is `null` or an empty string, a file name is generated from the current date and time. Specifying the file extension is optional, if not present a `rec` extension is added.

### command:video:stop
Instructs the robot to stop audio video recording. The payload for this request is empty.

### command:video:list
Instructs the robot to a list of available video recordings.

### media:video:remove
Instructs the robot to remove one or more video recordings. The payload for this request is
```json
{
  "filename": (mandatory) "filename", or "all" to remove all video recordings
}
```
Specifying the file extension is optional, if not present a `wav` extension is added.

### command:screen:image
Instructs the robot to show an image on the robot screen. The payload for this request is
```json
{
  "filename": (optional) image file name relative to the bridge image directory
}
```
The file must exist in the robot's `SanbotBridge/images` directory. If `filename` is not specified, the current image is removed from the screen, to display the main application window.

### command:speech:config
Instructs the robot to update the speech settings. The payload for this request is:
```json
{
  "reset": (optional) reset parameters to default values, one of [true, false],
  "reload": (optional) reload parameters from configuration file, one of [true, false],
  "save": (optional) save updated parameters, one of [true, false],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```
If `reset` or `reload` is `true`, text-to-speech parameters are reset to defaults or reloaded from the configuration file. Otherwise, the flexible parameters update the active text-to-speech settings. If `save` is `true`, the resulting settings are persisted; otherwise they remain active until changed again or the bridge service restarts.

### command:speech:say
Instructs the robot to start speaking. The payload for this request is
```json
{
  "text": (mandatory) phrase to say,
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```
The text-to-speech unit is responsible for updating the active text-to-speech parameters with the supplied flexible parameter values. The parameters will be semi-persistent and remain active until they are updated again or the bridge service is restarted.

### command:speech:stop
Instructs the robot to stop speaking. The payload for this request is empty.

### command:speech:listen
Instructs the robot to start listening. The payload for this request is
```json
{
  "language": (optional) language code
}
```
If the language is not specified the current configured language will be used.

### command:speech:sleep
Instructs the robot to stop listening. The payload for this request is empty.

### command:battery:config
Instructs the robot to update the battery charging properties. The payload for this request is:
```json
{
    "mode": (mandatory) one of ["auto", "ondemand"],
    "level": (optional) minimum battery level, one of [0, 10, 20, 30, 40]
}
```
The minimum battery level is ignored for manual charging mode. If the value is not specified or equal to 0 the current minimum level is left unchanged.

### command:battery:charge
Instructs the robot to start moving or cancel moving to the charging pile. The payload for this request is
```json
{
  "cancel": (optional) one of [true, false]
}
```
If `cancel` is omitted, the robot moves to the charging pile. If `cancel` is `true`, that movement is cancelled; if it is `false`, no cancellation is requested. The value may also be supplied as a number (`1`/`0`) or string (`"true"`/`"false"`, `"1"`/`"0"`).

### command:external:start
Requests Bridge to start the external module identified by its configured ID.

The `command:external:*` lifecycle commands apply only to clients installed as Android services on
the same device as Bridge and registered in Bridge's external module registry (`modules.json`).
WebSocket registration through `provides` enables request routing to a connected client.

Example payload for the Flow Runner module:

```json
{
  "module": "flowrunner"
}
```

The mandatory `module` property must match the entry's `id` in `modules.json`.

### command:external:stop
Requests Bridge to stop the local Android service for the external module identified by its
configured ID. The payload has the same mandatory `module` property as `command:external:start`:

```json
{
  "module": "flowrunner"
}
```

### Script file format

Scripts are UTF-8 text files. Empty lines are ignored, and the complete script is parsed before execution starts. Supported instructions are:

- `execute <JSON object>` executes a bridge command. The JSON must contain `"request": "command:<module>:<action>"` and may contain `id` and `data`. The JSON object may span multiple lines.
- `pause <seconds>` pauses execution. Fractional, non-negative values with millisecond precision are accepted.
- `startloop <count>` begins a loop. A count of zero skips the loop body.
- `endloop` closes the nearest open loop. Loops may be nested.

Example:

```text
startloop 2
execute {"request":"command:robot:move","data":{"direction":"forward","speed":3,"duration":10}}
pause 0.5
execute {"request":"command:robot:stop","data":{}}
endloop
```

## Media requests

REST media requests return binary image, audio, or video-recording data. Successful equivalent WebSocket requests return a JSON metadata frame followed by one binary frame containing the media payload.

Sanbot `.rec` recordings are proprietary recording files, not directly playable video files. Use the included conversion utility to unpack the recording and create an MP4 file; Python 3 and FFmpeg on the system path are required:

```sh
python tools/unpack_sanbot_rec.py recording.rec recording.mp4 --frame-rate 20
```

The frame rate defaults to 20 frames per second when `--frame-rate` is omitted. Specify the actual recording rate when it differs.

### media:camera:snapshot
Instructs the robot to capture a snapshot image. The payload for this request is
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```
If `camera` is omitted, the configured default camera is used. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras. A camera name may include a sensor suffix separated by a dash. The Orbbec camera supports `color`, `ir`, and `depth`; for example, `orbbec-ir` selects its infrared sensor.
The camera unit is responsible for updating the active camera parameters with the supplied flexible parameter values. The parameters will be semi-persistent and only remain active until they are updated again or the bridge service is restarted.

### media:camera:picture
Instructs the robot to capture a still image. The payload for this request is
```json
{
  "camera": (optional) camera name, one of ["sanbot", "head", "android", "body", "orbbec", "3d"],
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```
If `camera` is omitted, the configured default camera is used. The `head`, `body`, and `3d` values are aliases for the `sanbot`, `android`, and `orbbec` cameras. A camera name may include a sensor suffix separated by a dash. The Orbbec camera supports `color`, `ir`, and `depth`; for example, `orbbec-ir` selects its infrared sensor.
The camera unit is responsible for updating the active camera parameters with the supplied flexible parameter values. The parameters will be semi-persistent and only remain active until they are updated again or the bridge service is restarted.

### media:camera:face
Instructs the robot to return a cached face image. The payload for this request is
```json
{
  "index": (optional) last-in, first-out index of image to retrieve, default 0,
  "<flex1>": (optional) flexible parameter,
  "<flex2>": (optional) flexible parameter,
  ...
}
```

### media:audio:get
Instructs the robot to retrieve an audio recording. The payload for this request is
```json
{
  "filename": (optional) file name relative to SanbotBridge/audio
}
```
If no filename is specified, the currently cached WAV recording is returned. The filename is relative to `SanbotBridge/audio`; `.wav` is added when the supplied name has no extension.

## Events

Events are asynchronous, server-initiated WebSocket messages. They are broadcast to every authorized WebSocket session, including read-access sessions; REST clients do not receive events. Event availability depends on the robot hardware, the selected bridge units, and configuration such as enabled sensor, face-detection, speech-recognition, and home-alarm support.

Every event has the following envelope. The event id is generated by the bridge and is independent of request ids. The top-level `timestamp` is the bridge's local time including its numeric UTC offset. The `data` property is omitted when an event has no additional data.

```json
{
  "id": "evt-1",
  "timestamp": "2026-09-24T10:15:30.125+0200",
  "type": "event",
  "module": "sensor",
  "event": "touch_pressed",
  "data": {
    "sensorId": 1,
    "sensorName": "right_chin",
    "touched": true
  }
}
```

Sensor events are emitted only when the corresponding sensor is enabled. Orientation and infrared events are filtered using their configured sensitivity; infrared events are also rate-limited by their configured update interval. Speech-recognition events require the Sanbot ASR unit. Both TTS units publish `event:speech:speak`.

### event:robot:move

Indicates that the robot starts moving or changes direction. The event data is

```json
{
  "status": "status reported by the Sanbot SDK"
}
```

### event:robot:stop

Indicates that the robot stops moving. The event data is empty.

### event:robot:alarm

Indicates that the Sanbot home-alarm application reported an alarm. The event data is

```json
{
  "type": 2,
  "name": "intrusion"
}
```

The known alarm names are `obstruction`, `intrusion`, and `out-of-bounds`; unrecognized numerical types have the name `unknown`.

### event:led:whitelight

Returns the asynchronous result of `query:led:whitelight`. The event data is

```json
{
  "refid": "query-1",
  "brightness": 3
}
```

`refid` is present only when a reference id was supplied in the query.

### event:sensor:touch_pressed

Indicates that a touch sensor has been pressed. The event data is

```json
{
  "sensorId": 1,
  "sensorName": "right_chin",
  "touched": true
}
```

### event:sensor:touch_released

Indicates that a touch sensor has been released. The event data has the same shape as `event:sensor:touch_pressed`, with `touched` set to `false`.

### event:sensor:orientation

Indicates that the robot orientation changed sufficiently to pass the configured sensitivity threshold. The event data is

```json
{
  "timestamp": 1780215330,
  "yaw": 12.5,
  "pitch": -3.2,
  "roll": 1.0,
  "sensitivity": 90
}
```

The nested `timestamp` is expressed in Unix seconds and is separate from the formatted top-level event timestamp.

### event:sensor:obstacle_detected

Indicates that the obstacle detector reports that the robot is blocked. This event has no `data` property.

### event:sensor:obstacle_cleared

Indicates that the obstacle detector reports that the robot is no longer blocked. This event has no `data` property.

### event:sensor:pir_detected

Indicates that a passive infrared sensor detects motion. The event data is

```json
{
  "sensorId": 1,
  "sensorName": "pir_front",
  "detected": true
}
```

### event:sensor:pir_cleared

Indicates that a passive infrared sensor no longer detects motion. The event data has the same shape as `event:sensor:pir_detected`, with `detected` set to `false`.

### event:sensor:infrared

Provides aggregated active-infrared distance readings after the configured sensitivity threshold and update interval have been satisfied. The event data is

```json
{
  "timestamp": 1780215330,
  "sensorsFired": "1,2",
  "sensorData": [
    {
      "sensor": 1,
      "count": 4,
      "last": 20,
      "average": 22.5,
      "min": 18,
      "max": 28,
      "strength": 0.7666666666666667,
      "firstTimestamp": 1780215329,
      "lastTimestamp": 1780215330
    }
  ],
  "sensitivity": 90,
  "updateInterval": 1000,
  "strongest": {
    "sensorId": 1,
    "strength": 0.7666666666666667
  },
  "direction": {
    "x": 0.4,
    "y": 0.1,
    "label": "lower_center"
  }
}
```

The nested timestamps are expressed in Unix seconds. `strongest` and `direction` are present only when a strongest reading exists. The direction label combines `upper`, `middle`, or `lower` with `left`, `center`, or `right`; it is `none` when nothing is detected.

### event:sensor:voicelocate

Indicates the direction from which the robot detected a voice. The event data is

```json
{
  "angle": 45
}
```

### event:camera:stream_opened

Indicates that a shared live camera stream opened. The event data is

```json
{
  "handle": 1,
  "timestamp": 1780215330125,
  "capture": "capture-mode-id",
  "decode": "decode-mode-id"
}
```

The nested `timestamp` is expressed in Unix milliseconds. Sanbot camera events also contain `channel`; Orbbec camera events contain `sensor`.

### event:camera:stream_closed

Indicates that a shared live camera stream closed. The event data contains the fields from `event:camera:stream_opened` and the stream duration. If frames were received, it also contains the frame count and calculated frame rate.

```json
{
  "handle": 1,
  "timestamp": 1780215390125,
  "capture": "capture-mode-id",
  "decode": "decode-mode-id",
  "duration": "60000 ms",
  "frameCount": 900,
  "averageRate": "15fps"
}
```

Sanbot camera events use `frameRate` instead of `averageRate`. As with the open event, camera-specific `channel` or `sensor` data may also be present.

### event:camera:face

Indicates that Sanbot face detection produced a frame containing face data. The event data is

```json
{
  "faceCount": 1,
  "frameId": "frame-id",
  "face-1": {
    "left": 120,
    "top": 80,
    "right": 260,
    "bottom": 300
  }
}
```

`frameId` is optional. Each detected face adds a rectangle named `face-1`, `face-2`, and so on.

### event:audio:play

Indicates that audio playback started, completed, or failed. The event data is

```json
{
  "id": "playback-1",
  "source": "audio/example.mp3",
  "type": "file",
  "stream": "MUSIC",
  "status": "completed",
  "next": {
    "id": "playback-2",
    "source": "https://example.com/next.mp3"
  }
}
```

The event status is `playing`, `completed`, or `error`. When the current item completes or fails and the Bridge starts preparing another item from the queue, the event includes `next` with that item's playback ID and source. If no item starts preparing, the event omits `next`. A later stop or replacement can still interrupt the selected item.

### event:audio:record

Indicates that an asynchronous audio recording completed. The event data is

```json
{
  "status": "completed",
  "size": 32044,
  "file": "/absolute/path/to/recording.wav"
}
```

`file` is present only when saving was requested. Its value is `<save_failed>` when the recording completed but saving failed.

### event:speech:awake

Indicates that the speech engine's wake/sleep state changed. The event data is

```json
{
  "awake": true
}
```

### event:speech:recognize_start

Indicates that speech recognition started. This event has no `data` property.

### event:speech:recognize_stop

Indicates that speech recognition stopped. This event has no `data` property.

### event:speech:recognize_text

Provides text returned by speech recognition. The event data is

```json
{
  "text": "recognized text",
  "engine": "recognition engine",
  "isLast": true
}
```

### event:speech:recognize_volume

Indicates that the reported speech-recognition volume changed. The event data is

```json
{
  "volume": 42
}
```

### event:speech:recognize_error

Indicates that speech recognition reported an error. The event data is

```json
{
  "code": 1,
  "subcode": 0
}
```

### event:speech:speak

Reports speech synthesis progress or an error fpr instance

```json
{
  "id": "1",
  "engine": 0,
  "status": "speaking",
  "progress": 50
}
```
or 
```json
{
  "id": "1",
  "engine": 0,
  "status": "error",
  "code": -1
}
```
