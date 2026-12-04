# Gym Buddy Result Analysis

- **Emulator benchmark date** · 24 November 2026, India Standard Time
- **Emulator benchmark build** · Android debug build from the working tree based on commit `d0ae907`
- **Emulator benchmark device** · Pixel 7 Android emulator, Android 17, x86-64

## Summary

The first human squat trial had matching totals of **10 performed and 10 counted**. The follow-up trial exposed undercounting. The participant performed **17 squats** to reach **10 counted**, a shortfall of **7**. The app measured **7.8 seconds** to first lock in the follow-up, compared with the participant’s estimate of about **25 seconds** in the first trial. The separate empty-scene emulator run measured callback performance and exercised workout setup and demo occupancy updates.

## Human Squat Trial

Evidence comes from the participant’s observations and the supplied `EXCERCISE.PNG` results screenshot. The screenshot shows the app in an emulator window. The participant described the camera input as a phone on a PC table, so the camera source and connection still need confirmation.

| Measurement | Result |
| --- | --- |
| Participants and sessions | 1 participant, 1 squat session, 0 reported push-up sessions |
| Camera placement | Approximately 4 ft (1.2 m) from the participant and 3 ft (0.9 m) above the floor on a PC table |
| Repetitions | 10 manually reported, 10 app-counted, 0 absolute count error |
| Workout completion | 1 set completed, 98.2 s total workout time |
| Rep duration | 1.8 s average, fastest rep 2 at 1.4 s, slowest rep 1 at 2.7 s |
| Peak knee flexion | 122.0° average as reported by the app, with the highest value on rep 8 and lowest on rep 9 |
| Initial lock | Approximately 25 s, participant estimate. Lock was eventually achieved in 1 of 1 attempts. |
| Tracking after lock | Participant reported that the app continued to follow them. A deliberate leave-and-return trial was not recorded. |
| Evidence | `EXCERCISE.PNG`, showing rep duration, peak knee flexion, and squat movement charts |

The aggregate rep counts agreed in this session. A timestamped recording is needed to identify matched reps, misses, and false detections individually. The recorded 98.2 s is the whole workout time, while the 1.8 s average describes each counted movement. The 25 s wait for initial lock is the main observed usability issue. One trial gives a baseline for follow-up comparisons.

### Follow-Up Squat Trial

| Measurement | Result |
| --- | --- |
| Reps performed and counted | 17 participant-reported, 10 app-counted. Net undercount of 7. |
| Counted-to-performed ratio | 10 ÷ 17 = 58.8%. Per-rep recall requires timestamp matching. |
| Set and workout time | 1 of 1 sets, 100.8 s total |
| Counted rep movement | 15.2 s total, 1.5 s average per rep, 118.9° average peak knee flexion |
| Time to first lock | 7.8 s, measured from workout start |
| Callbacks with required joints | 1,088 of 1,395 (78.0%). The other 307 callbacks lacked at least one required joint under that build’s rules. |
| Callback throughput | 13.8 mean FPS, 15.0 median one-second FPS, 0 lowest complete one-second FPS over 101.0 s |
| Submit-to-callback latency | 78.0 ms median, 130 ms P95, 1,395 samples |
| Camera and runtime | Rear input, 480 × 640. Gym Buddy 1.0 (1), Android 17 emulator, `sdk_gphone64_x86_64` / `ranchu`. |

The zero-FPS minimum shows that at least one complete one-second interval had no callbacks. The summary provides no timestamps for the missed reps or missing joints. It cannot establish whether each missed rep coincided with landmark loss or a rep-counting rule. The updated counter allows a continuous descent-to-ascent transition and uses hip, knee, and ankle visibility for counting. Shoulder visibility remains necessary for torso coaching. The 78.0% coverage figure reflects the earlier rules, which also required the shoulder. Validation of the updated counter requires a new human trial.

### Quick Analyze Retest

The participant reported **6 squats performed and 5 counted**, a net undercount of **1** (5 ÷ 6 = **83.3%** counted-to-performed). This retest followed the continuous-ascent update. The short trial still showed undercounting. A timestamped recording is needed to identify which movement the app missed and why.

### Measurements for the Next Human Trial

| Area | Capture for the report |
| --- | --- |
| Test setup | Exact test date, build or commit, device and chipset, Android version, camera source and lens, analysis resolution, lighting, and warm-up duration. The first trial did not record these values. |
| Rep validation | Manual and app totals plus timestamp-matched true positives, missed reps, and false detections for each exercise. No human push-up results are available yet. |
| Tracking performance | Copy the app’s time to first lock, callback count, count with required joints, measurement duration, mean and median FPS, lowest complete one-second FPS, and median and P95 submit-to-callback latency. These are unavailable for the first trial. The app measures lock from workout start and measures latency once per matched callback during active sets. |
| Coaching validation | Label trials and count correct classifications separately for squat depth, squat torso lean, push-up hip sag or pike, and elbow extension. |
| Workflow checks | Record passes and total attempts for initial lock, re-entry after loss, camera switch, and workout completion. Group camera trials by front and rear lens. Keep IoT checks separate from exercise trials. |
| Evidence and failure cases | Save the session recording or results screenshot and note each delayed lock, lost track, or rep discrepancy with its timestamp. |

CPU, memory, and battery figures can be added to a dedicated performance run if required. Guide and institution details belong on the project cover page.

## Empty-Scene Emulator Camera Performance

The performance sample used the last 12 matched Logcat records per mode, at roughly one-second intervals. FPS is the throughput of pose-result callbacks, including frames with zero landmarks. Each latency reading is for the frame logged at the end of its interval, measured from the start of frame analysis through processing the pose result. The averages below give equal weight to each logged sample.

| Mode | Samples | Mean FPS | FPS range | Mean latency | Latency range | Pose detected |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Squat | 12 | 6.21 | 3.38–8.30 | 337 ms | 179–771 ms | 0 of 12 |
| Push-up | 12 | 6.99 | 5.85–8.20 | 306 ms | 158–413 ms | 0 of 12 |

The Squat sample had the largest delay at 771 ms. The two FPS ranges overlap, and both modes used the same pose model on frames without a detectable person. A physical-device trial with a person in view would measure performance while the exercise analyzers and coaching overlays are active.

## Functional Results

| Check | Observed result |
| --- | --- |
| Install and launch | APK installed successfully and opened the Gym Buddy home screen. |
| Quick Analyze | The camera opened in Squat mode. Selecting Push-up switched the active exercise in Logcat, and pose processing continued. |
| Workout Mode | Both routines showed defaults of three sets of ten reps. In Squat setup, the controls changed the targets to two sets of eleven reps. Start workout opened the Squat camera with zero reps and the setup prompt. |
| Gym occupancy fallback | The default emulator endpoint at `10.0.2.2:8080` left the card in the “Gym occupancy unavailable” state after refresh. |
| Gym occupancy demo | With a debug build pointed at `127.0.0.1:8080` and ADB port forwarding enabled, the app showed three people. After a simulated entry and refresh, it showed four people with “Updated just now.” |
| Exercise accuracy | See the human squat trial for aggregate count agreement. Frame-level posture validation requires labeled exercise footage. |

## Automated Verification

The `testDebugUnitTest` suite reported **37 passed, zero failures**. The tested behavior includes Squat phase and rep logic, Push-up body alignment, setup lock and tracking recovery, posture cues, landmark filtering, workout-session state, and occupancy data handling. These tests use controlled inputs and complement the emulator checks.

## Exercise Accuracy Evaluation

For a physical-device run, manually tally reps and label correct form and clearly visible faults in the same recording. Compare the app’s count and red joint or limb cues against those labels. Record rep-count error as the absolute difference between app and manual counts, and report posture precision and recall by fault type. Include checks that lock dismisses the guide, tracking resumes after the subject re-enters frame, and the workout results agree with the completed sets and reps. The live Form percentage represents the share of available posture rules passed on the current frame.

## Logcat Sample Details

The underlying records came from the `PosePerformance` and `PoseBenchmark` tags. Each cell lists **FPS / latency in ms**. Rows show record order within each mode.

| Record | Squat | Push-up |
| ---: | ---: | ---: |
| 1 | 6.22 / 247 | 6.99 / 325 |
| 2 | 3.38 / 771 | 6.35 / 361 |
| 3 | 5.35 / 492 | 6.29 / 389 |
| 4 | 6.79 / 367 | 7.31 / 372 |
| 5 | 6.76 / 260 | 7.12 / 318 |
| 6 | 6.14 / 310 | 5.85 / 173 |
| 7 | 8.30 / 179 | 7.67 / 233 |
| 8 | 5.70 / 337 | 6.10 / 413 |
| 9 | 6.39 / 295 | 8.20 / 330 |
| 10 | 6.21 / 374 | 7.92 / 158 |
| 11 | 7.64 / 183 | 6.06 / 328 |
| 12 | 5.61 / 229 | 8.00 / 273 |
