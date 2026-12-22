# IntruderSelfie

IntruderSelfie snaps a front-camera photo **every time the screen is unlocked** with a precise timestamp.

![Screenshot](en-US/images/phoneScreenshots/1.png)

## Key points
* Runs as a **foreground service**. On Android 14 and later, open the app once after each reboot to resume detection.
* Works **offline** – all three AI models ship in the APK.
* Compatible with Android 8 → 15 (API 26-35).

## How it works
1. Install, grant Camera & Notification permissions once.
2. A persistent notification “Watching for unlocks…” appears; you can minimise the app.
3. Each unlock triggers a photo saved to Pictures/IntruderSelfie.
4. The app processes photos locally. Other gallery or backup apps may sync the shared Pictures folder.

## Optional capture settings
* **Low-light screen flash** briefly lights the display below 10 lux. It needs a light sensor and Display over other apps permission.
* **Save location** requests precise or approximate location during unlock capture. The app accepts GPS or network fixes up to two minutes old. A fresh fix may be unavailable before capture finishes.
* Both settings default to off. Tap a photo and scroll down for timestamps, available camera settings, light level, flash status and location details.
* Capture logs stay in private app storage outside the JPEG and Android backup. Deleting a photo in the app removes its log. External deletion may leave a log until app data is cleared.

## Face recognition
Open **Faces** and select **Scan my face**. Follow the three pose prompts and save the scan. Repeat with and without glasses. The camera estimates a 3D mesh to guide enrollment. Matching compares face embeddings from these views. It cannot verify liveness or authenticate an unlock.

Use **Scan gallery** for local grouping in batches of 40 accessible images, up to 150 groups per session. Tap a preview to save that face. Only enroll people who agree. Grouping can make mistakes. Only the chosen representative becomes a sample. Unconfirmed groups clear when leaving Faces. Each profile keeps the latest 12 samples in private, backup-excluded storage. Removing a profile clears its samples. Historical names remain in existing photo logs.

After enrolling your face, each new unlock with a detected non-owner face can trigger a notification, including named people. Silent mode defaults to on. Disable it for audible alerts, subject to Android channel settings. Missed detections and incorrect matches are possible.

The APK includes [YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) for detection, [SFace](https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface) for matching, and [MediaPipe Face Mesh](https://github.com/google-ai-edge/mediapipe/tree/master/mediapipe/modules/face_landmark) for scan guidance. See the licenses under `app/src/main/assets/models`.

## Privacy & Security
- No analytics, trackers, or background network traffic.
- Source code is publicly available for review.

## License
This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.
