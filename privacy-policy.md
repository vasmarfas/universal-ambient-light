# Privacy Policy

**Last revised:** 2026-12-22

**Universal Ambient Light** ("we," "our," or "us") is committed to protecting your privacy. This Privacy Policy explains how we collect, use, and safeguard your information when you use our mobile application (the "Service").

## 1. Information Collection and Use

### Screen and camera
When you start MediaProjection capture, Android asks for permission to share your screen through MediaProjection. Camera mode uses the selected camera to sample the scene and calibrate the TV area. Both modes use image frames to control the lights. Stop capture from the app or its notification.

If you choose scrcpy, ADB Stream or ADB Screenshot, the app uses an authorized Android Debug Bridge (ADB) connection to this device to capture screen frames for the lights. These modes can keep capturing while other apps are visible. Scrcpy runs a bundled video server without audio or input control. ADB Stream uses the system screen recorder and ADB Screenshot reads individual frames. The app stores the ADB key in its private files. To revoke access, remove the paired device or revoke debugging authorizations in Android developer options.

If you enable phone control on a TV, a paired phone can change settings, start capture, launch apps and send button presses, text and pointer input through the TV. ADB setup can send a pairing code from the phone to the TV. Only pair devices you trust. To disconnect paired phones, change the pairing code on the TV. On compatible TCL TVs, the app can read the panel backlight level to adjust the lights.

In the full build, you can also enable the accessibility service to take screenshots or select shell, root or device-specific capture where supported. The screencap fallback can write a temporary PNG to the app cache and attempts to delete it after reading. The full build also offers ADB permission grants and automatic pairing.

### Microphone (Color Music)
The Color music effect uses the microphone (`RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE`) or, if you choose "Sound of this device", the audio output of the device (Android Visualizer, `MODIFY_AUDIO_SETTINGS`) only while that effect is running.
*   **Purpose:** The sound is split into frequency bands to set the colors and brightness of your lighting.
*   **Privacy:** Audio is processed locally in memory, block by block. It is **never** recorded, saved to storage, or transmitted to any external server or third party.

### USB and Network Communication
Most outputs send color values and commands to the lights you configure. Hyperion and HyperHDR can receive image frames from your screen or camera over an unencrypted TCP connection. Anyone able to inspect that connection could see the frames. Use a trusted server and network. Review the server's own storage and access settings.

Optional usage access lets the app identify the foreground app to apply its configured lighting delay.

### Storage Access
We may request access to your device's storage (`READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`).
*   **Purpose:** To save and load your personal configuration files (settings, LED profiles) and, if enabled by you, to write debug logs.
*   **Scope:** We only access files related to the application's operation.

## 2. Permissions

To function correctly, the app requires specific permissions:
*   **Display over other apps (`SYSTEM_ALERT_WINDOW`):** To function in the background while you use other apps.
*   **Foreground Service:** To keep the ambient light service running effectively.
*   **Boot Completed:** To automatically start the service when you turn on your device (if enabled in settings).
*   **Post Notifications:** To show the persistent notification required for the foreground service.

### Updates
The Google Play build uses Google Play for updates. The full build (GitHub and RuStore) contacts the GitHub releases API on startup. GitHub receives the request IP address and the app version in the user agent. If you accept an update, the app downloads the APK from GitHub, verifies it and asks the Android package installer to update this app. Android may request installation permission or confirmation. See the [GitHub privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement).

## 3. Third-Party Services

Release builds use Google Firebase. Analytics records usage events, app and device information and settings such as the controller protocol. Crashlytics reports crashes, stack traces and diagnostic logs. Performance Monitoring collects performance metrics such as startup and network timings. Remote Config retrieves configuration values. Depending on the SDK and settings, requests can include installation or app instance identifiers, advertising identifiers and network metadata. These services help diagnose problems and measure feature usage.

See [Firebase privacy and security](https://firebase.google.com/support/privacy) for Google's data handling and retention practices. When reporting an issue, remove personal information and credentials from logs before posting.

## 4. Children’s Privacy

Our Service does not address anyone under the age of 13. We do not knowingly collect personally identifiable information from children under 13.

## 5. Security

Keep your controllers and lighting server on a trusted network. Do not expose unencrypted controller or image streams to the public internet. If you use ADB, disable debugging when you no longer need it.

## 6. Changes to This Privacy Policy

We may update our Privacy Policy from time to time. Thus, you are advised to review this page periodically for any changes. We will notify you of any changes by posting the new Privacy Policy on this page.

## 7. Contact Us

If you have any questions or suggestions about our Privacy Policy, do not hesitate to contact us.

**Developer:** vasmarfas
**Contact:** https://github.com/vasmarfas/universal-ambient-light/issues
