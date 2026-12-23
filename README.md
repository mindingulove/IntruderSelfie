# IntruderSelfie

IntruderSelfie requests a front-camera selfie when the lock screen wakes. A notification or accidental wake can also trigger a capture.

![Screenshot](en-US/images/phoneScreenshots/1.png)

## Key points
* Runs as a **foreground service**. On Android 14 and later, open the app once after each reboot to resume detection.
* Face recognition and gallery filtering work **offline** with models bundled in the APK.
* Compatible with Android 8 → 15 (API 26-35).

## How it works
1. Install, grant Camera & Notification permissions once.
2. A persistent monitoring notification appears. You can minimize the app.
3. The app holds one photo until the phone unlocks or the screen turns off, then saves it to Pictures/IntruderSelfie. If Android blocks the camera while locked, the service can retry after unlock.
4. A missing, blurry, small or poorly lit face triggers up to three retries while the screen stays on. The app keeps the first usable shot or falls back to the original if all retries fail. If the photo is poor, use **Show filtered** to review the retained photo.
5. Photo details show **Unlocked**, **Failed attempt** (reported failure and no unlock), or **Not unlocked** (screen off without a reported attempt). A successful unlock retains the earlier failure count.
6. The app processes photos locally. Other gallery or backup apps may sync the shared Pictures folder.

## Optional capture settings
Open the gear next to the Gallery title for capture settings. On Faces use the gear beside Myself for notifications and the gear beside Other people for gallery scanning and filtering.

* **Low-light screen flash** adjusts brightness below 10 lux, reaching full strength at 1 lux or less. It needs a light sensor and Display over other apps permission.
* **Save location** requests precise or approximate location during unlock capture. The app accepts GPS or network fixes up to two minutes old. A fresh fix may be unavailable before capture finishes.
* **Save network** records the active connection at capture time, including the Wi-Fi SSID or mobile carrier when available. Wi-Fi names require precise location permission and system Location enabled.
* **Log failed attempts** requires Android Device Admin approval for login monitoring. Failures are recorded in history and associated with the current lock-screen photo. The camera may be busy or unavailable while locked. The app never records the entered credentials.
* **Intruder activity timeline** is off by default. Enable it in Gallery settings and grant Android Usage Access. After a successful unlock with a detected non-owner, the app reads foreground app transitions for that session when the screen turns off, locks or monitoring ends. Open the selfie in Gallery to see reported app and screen names and estimated durations. Android may omit events or provide only package and activity class names. Usage events cannot establish who used an app or what they read or typed. Deleting the selfie in the app removes the timeline.
* **Unlock history** keeps the latest 500 events locally, including attempts without photos. Deleting a photo leaves this event history intact.
* Tap a captured photo and scroll down for the result, attempt time, logged failures, camera settings, light level, flash status, network and location when available.
* Capture logs stay in private app storage outside the JPEG and Android backup. Deleting a photo in the app removes its log. External deletion may leave a log until app data is cleared.

## Face recognition
Open **Faces → Myself** and select **3D scan** or **Photo**. Follow the three pose prompts and save the scan. Repeat with and without glasses. The camera estimates a 3D mesh to guide enrollment. Matching compares face embeddings from these views. It cannot verify liveness or authenticate an unlock.

Under **Myself**, review or delete individual samples. Older samples saved without thumbnails keep working. Tap a sample to move it to another person.

Under **Other people**, allow photo access once. The app checks accessible photos automatically while open, even when switching tabs. It stores face crops, matching vectors and processed photo IDs in a private, backup-excluded database. It skips unchanged photos, resumes interrupted work and removes entries for deleted or inaccessible photos. Turn off **Automatic gallery scan** to pause, then choose **Clear scanned groups** to erase the index without removing enrolled profiles. Tap a group to browse its photos. Hold a face or photo to start multi-select and use the top menu to name or hide the selection. Only enroll people who agree. Grouping can make mistakes. Only the chosen representative becomes a sample. Profiles keep up to 12 recent scan or picker samples with cropped thumbnails in private, backup-excluded storage. Removing a profile clears its samples. Historical names remain in existing photo logs.

**Myself** also stores linked Gallery samples and up to 12 automatic matches. A manual **Me** label stays visible even if the face falls below the sample threshold. Automatic enrollment requires a clear single face with a cosine similarity of at least 0.65 to a confirmed owner sample and a margin of at least 0.15 over other profiles. Automatic samples help match Gallery photos. Only confirmed samples qualify further matches and determine face alerts.

Gallery automatically rechecks old and new unlock selfies when you add, rename or remove samples. The Mine filter includes recognized owner photos. Gallery badges show the strongest match or **Not recognized**. Tap a People album to view one person’s selfies. Ungrouped photos appear below albums on both tabs. Gallery shows unlock selfies and Faces also includes accessible device photos without a group. Use All in Gallery to see ungrouped and grouped captures in separate sections. Use Back to return. Hold a photo to start multi-select, tap more photos, then use the top menu to label, hide or delete the selection. Manual names take precedence when grouping. Capitalization, accents and spaces are ignored when matching names. Other similar spellings appear as suggestions. Each photo has one manual label that overrides automatic recognition. Open a photo to optionally enroll a particular face. Hidden items stay on the device and can be shown again.

Both tabs hide likely memes, animals, drawings and low-quality faces by default. A bundled ML Kit image labeler identifies common image categories. The filter estimates blur, face size, lighting, flat regions and caption patterns. It can misclassify photos. Use **Show filtered** to review them. Filtering does not delete images or suppress unlock alerts.

Open a group and choose **Not from this group** in the photo menu or multi-select menu to correct a match. This keeps the original and other group memberships. Unnamed group corrections are stored in the gallery index and reset if you clear that index. When viewing a photo, tap an individual face crop to enroll just that face. The main gallery keeps one primary label per photo.

After enrolling your face, each new unlock with a detected non-owner face can trigger a notification, including named people. Silent mode defaults to on. Disable it for audible alerts, subject to Android channel settings. Missed detections and incorrect matches are possible.

The APK includes [YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) for detection, [SFace](https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface) for matching, and [MediaPipe Face Mesh](https://github.com/google-ai-edge/mediapipe/tree/master/mediapipe/modules/face_landmark) for scan guidance. See the licenses under `app/src/main/assets/models`.

## Privacy & Security
- The app processes face images and matching vectors locally. Photos saved to the shared Pictures folder may be synced by other apps.
- Source code is publicly available for review.

## License
This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.
