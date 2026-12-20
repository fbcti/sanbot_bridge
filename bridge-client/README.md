## Browser clients

The `bridge-client` directory contains standalone browser clients that require no application build step. Open a client in a modern browser on a computer that can reach the robot. The bridge service must be running before a client can connect. The default bridge port is `8088`, and the default API key is `sanbot-bridge`.

### REST console

Open `bridge-client/rest-console.html` to explore and invoke the REST API through a Swagger interface.

1. Enter the bridge base URL, for example `http://10.30.12.111:8088`, and select **Apply**.
2. Enter the configured API key and select **Apply**. Public helper and most info requests do not require it; `info:bridge:config`, command requests, and media requests do.
3. Expand an operation in the Swagger list, select **Try it out**, provide its parameters or JSON request data, and select **Execute**.

The page also provides direct status and head-light tests and an infrared-sensor heat map. It stores the selected base URL and API key in browser local storage when available. Because Swagger UI is loaded from `unpkg.com`, this console requires internet access when it is first loaded unless those assets are already cached by the browser.

### WebSocket console

Open `bridge-client/websocket-console.html` to send WebSocket requests and inspect responses, binary frames, and pushed events.

1. Select a robot target, enter the configured API key, and select **Connect**.
2. Select `full`, `module`, or `read` access and choose **Authorize** once the socket is connected. Only `full` is exclusive. Enter **Uses Module** to scope `module` access; multiple clients may use the same module.
3. Choose a request from **Quick Template**, adjust the generated JSON if needed, and send it.

The request builder covers the available info, query, command, flow, and media requests. The traffic panel shows sent messages, responses, events, and binary-frame information. Continuous camera streaming remains available through the HTTP camera endpoints rather than the WebSocket connection.

### Dashboard console

Open `bridge-client/dashboard-console.html` for a simplified, button-oriented robot demonstration. This is the compiled, standalone dashboard and can be opened directly or copied without its source files.

Enter the **Bridge address** as `host:port`, then select **Connect** and **Authorize**. The default is `10.30.12.111:8088`. The dashboard uses the `/json` WebSocket endpoint and remembers the address when local storage is available. It ignores operations until authorization succeeds. **Show Log** displays WebSocket traffic, and the text field at the bottom sends a speech request. The editable page structure is in `bridge-client/dashboard-console-source.html`. The title, labels, command buttons, and input action are defined in `bridge-client/dashboard-console-source.js`, which assigns its definitions to `window.SANBOT_DEMO_CONFIG`. Request templates may use `{{requestId}}`, `{{apiKey}}`, and `{{input}}`; the page replaces these placeholders before sending a request.

To create a single HTML file with the configuration embedded, run:

```powershell
.\bridge-client\dashboard-console\dashboard-console-compile.bat
```

The script validates the source files and generates the standalone `bridge-client/dashboard-console.html`. Re-run it after changing either `dashboard-console-source.html` or `dashboard-console-source.js`.
### Audio console

Open `bridge-client/audio-console.html` to listen to the robot microphone. The console sends `audio:open` with the API key, omits the optional speaker `data.format`, and plays the 8 kHz mono PCM described by the response.

1. Enter the audio WebSocket address, for example `http://10.30.12.111:8088/audio`.
2. Enter the configured API key.
3. Select **Listen** to play the microphone stream and **Stop** to disconnect.

### Camera console

Open `bridge-client/camera-console.html` for camera and media checks.

1. Enter the HTTP bridge URL and API key.
2. Select **Start Preview** to attach the MJPEG video stream, or **Open Feed Tab** to open the stream directly.
3. Use **Refresh Image** to retrieve a current camera image, **Refresh Face** to retrieve the latest cached face image, or **Check Status** to inspect the bridge status response.

The page displays the generated MJPEG URL so it can be copied into another compatible viewer. Camera selection and configuration are performed through the REST or WebSocket console.

Use the [Audio Console](audio-console.html) to listen to the live microphone stream.
