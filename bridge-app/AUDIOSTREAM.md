# Audio Streaming Design

## Goal

Stream audio captured by the Sanbot microphone API to a receiver, initially a web browser, with low latency and without waiting for a complete WAV recording.

The Sanbot media API supplies audio as:

- 8 kHz sample rate
- Mono
- Signed 16-bit little-endian PCM (`pcm_s16le`)
- Frames delivered through `MediaStreamListener.getAudioStream()`

At this format, uncompressed audio requires only 16 KB/s, so raw PCM is appropriate for a LAN proof of concept. It avoids adding an encoder to the robot and minimizes CPU usage.

## Recommended Architecture

Use a dedicated WebSocket audio endpoint that sends raw PCM as binary messages.

```text
Sanbot MediaStreamListener
        |
        +-- AudioFrameBuffer --> existing buffered WAV recording
        |
        +-- AudioStreamHub --> bounded subscriber queues
                                  |
                                  +-- WebSocket sender --> browser
```

Do not stream from `BridgeAudioUnit.recordAudio()`. That method waits until recording finishes and returns a complete in-memory WAV file. Live streaming should branch from the audio frames as they arrive in `SanbotCameraManager.FrameListener.getAudioStream()`.

### Responsibilities

`SanbotCameraManager` should:

- Own an `AudioStreamHub`.
- Open the Sanbot sub-stream when the first recording or streaming client starts.
- Forward incoming PCM frames to both the existing `AudioFrameBuffer` and `AudioStreamHub` as required.
- Close the Sanbot sub-stream when neither recording nor streaming needs it.
- Continue using the lowest-resolution sub-stream to minimize the unavoidable video-processing overhead of the Sanbot API.

`BridgeAudioUnit` should:

- Expose operations to start and stop live audio streaming.
- Coordinate streaming with playback and buffered recording states.
- Report streaming status and errors.
- Avoid implementing socket delivery directly.

`AudioStreamHub` should:

- Maintain active subscribers.
- Clone each incoming PCM frame once where practical.
- Place frames in bounded queues.
- Deliver frames from worker threads rather than the Sanbot callback thread.
- Drop the oldest queued frame when a receiver is too slow.
- Track frame, byte, and dropped-frame counts.
- Allow multiple receivers to share one Sanbot capture stream.

The WebSocket transport should:

- Authenticate the receiver before streaming.
- Send stream metadata before binary audio data.
- Send binary frames from a dedicated worker.
- Remove the subscriber and release resources when the connection closes.

## WebSocket Endpoint

Prefer a dedicated endpoint such as:

```text
ws://<robot-address>:8088/audio
```

A separate endpoint keeps continuous audio frames isolated from bridge commands, events, and one-off media responses on the existing control WebSocket.

Browser WebSocket clients cannot add arbitrary HTTP authorization headers. Authentication should therefore use an initial JSON authorization message or another mechanism compatible with the existing bridge authorization model.

## Stream Protocol

After authorization, the server should send a JSON metadata message:

```json
{
  "type": "audio-start",
  "format": "pcm_s16le",
  "sampleRate": 8000,
  "channels": 1,
  "bitsPerSample": 16
}
```

Each subsequent WebSocket binary message should contain one PCM chunk. A small binary header is recommended so receivers can detect frames dropped by the server:

```text
uint32 sequence number
uint64 capture timestamp in milliseconds
byte[] little-endian PCM payload
```

Header integers should use network byte order. The PCM payload remains little-endian.

On shutdown or an error, send a final JSON message when possible:

```json
{
  "type": "audio-stop",
  "reason": "client_request"
}
```

## Backpressure and Threading

The Sanbot `getAudioStream()` callback must remain fast. It must not perform socket writes or wait for a receiver.

Each subscriber should have a small bounded queue. Approximately 250-500 ms of audio is sufficient. When full, discard the oldest frame before inserting the newest one. Preserving live timing is more important than delivering stale audio.

WebSocket writes should use the existing per-session send lock or an equivalent mechanism so frames cannot interleave. A slow or disconnected receiver must not block other subscribers or the Sanbot callback.

## Browser Playback

The browser should:

1. Create and authorize the WebSocket.
2. Set `binaryType` to `"arraybuffer"`.
3. Read and validate the stream metadata.
4. Parse the optional sequence/timestamp header.
5. Interpret the payload as little-endian signed 16-bit samples.
6. Convert samples to Web Audio floating-point values:

   ```javascript
   floatSample = int16Sample / 32768;
   ```

7. Maintain a jitter buffer of approximately 100-200 ms.
8. Play through an `AudioWorklet` or schedule 8 kHz `AudioBuffer` objects with `AudioBufferSourceNode`.

The browser's Web Audio implementation can resample 8 kHz audio to the output device's sample rate. An `AudioWorklet` is preferred for reliable continuous playback. `ScriptProcessorNode` can be retained as a deprecated compatibility fallback.

Browser autoplay restrictions require `AudioContext.resume()` to be called following a user gesture, such as clicking a **Listen** button. `AudioWorklet` may also require a secure browser context; deployment over HTTPS/WSS should be considered for production use.

## Recording and Streaming Together

Streaming and buffered WAV recording should receive independent copies of the live frames. They must not consume from the same queue because one consumer would remove frames needed by the other.

The Sanbot sub-stream should use reference-counted or explicit client ownership:

```text
sub-stream required = recording active OR one or more stream subscribers
```

Stopping one operation must not close the Sanbot stream while another operation still needs it.

## Why Not Stream WAV Files?

The current recording path reserves a WAV header, buffers all PCM data, and fills in the final data length when recording stops. That format is suitable for downloads but not ideal for an indefinite live stream.

Streaming a WAV file with an unknown length is inconsistently handled by browsers and generally introduces more buffering. Raw PCM over WebSocket gives explicit framing and predictable low latency.

## Future Upgrade: Opus or WebRTC

Raw PCM should be used for the initial LAN implementation. Consider Opus/WebRTC later if requirements include:

- Streaming over the internet
- Lower bandwidth
- Packet-loss recovery
- Adaptive jitter handling
- Echo cancellation
- Browser-native media tracks
- Two-way audio

WebRTC would require an Opus encoding path, RTP transport, signaling, and potentially ICE/STUN/TURN support. That complexity is not justified for the initial 16 KB/s LAN stream.

## Suggested Implementation Order

1. Add `AudioStreamHub` with bounded queues and diagnostics.
2. Forward Sanbot PCM frames to the hub from `FrameListener.getAudioStream()`.
3. Make Sanbot sub-stream ownership support both recording and streaming clients.
4. Add the dedicated authenticated `/audio` WebSocket endpoint.
5. Send metadata and binary PCM frames from a worker thread.
6. Build a browser receiver using Web Audio and a small jitter buffer.
7. Test simultaneous streaming and WAV recording.
8. Test disconnects, slow receivers, dropped frames, and service shutdown.

