# Visual exercise coaching architecture

## Pipeline

`MainActivity` crops and rotates each CameraX analysis frame, records its dimensions against the MediaPipe timestamp, and submits it asynchronously. Raw landmarks drive the person lock and missing-part prompts. A returned frame also becomes a `PoseObservation`, which `PoseTemporalFilter` validates and smooths before exercise analysis. Analysis code has no CameraX or View dependency, so recorded observations can be replayed later.

The concerns remain separate:

- `ExerciseSetupController` manages person lock and landmark coverage.
- `SquatAnalyzer`: NOT_READY, STANDING, DESCENDING, BOTTOM, ASCENDING.
- `WorkoutSessionManager`: workout and set progress.

`ExerciseProfile` declares the body parts needed for each exercise. Squat counting requires a visible hip, knee and ankle on either side. Torso coaching also needs the shoulder. Push-up requires a shoulder, elbow, hand, hip and either a knee or an ankle on one side.

## Camera setup cards

Each exercise opens a setup card with a camera angle, a starting pose diagram, and the joints the camera needs to see. The card names missing joints when the camera can see part of the body. It can be hidden or reopened with the Setup button and folds away automatically once full coaching coverage is stable and the card has had time to display.

Minimum coverage still controls scoring. For example, squat rep counting can work with the hip, knee and ankle visible on one side, while the setup card also checks for a shoulder, heel and toes so torso and heel coaching can work. Bench press needs joints on both sides. The HUD names missing scoring landmarks after 500 ms of persistent loss.

## Temporal pose and squat analysis

`PoseTemporalFilter` requires 0.60 landmark visibility, clears history after 350 ms, and applies an 80 ms EMA time constant. A displacement above four body lengths per second needs a second nearby sample before the joint anchors at its new position.

`SquatAnalyzer` uses aspect-corrected image geometry and body-relative signals:

- hip height relative to ankle, normalized by upper plus lower leg length
- normalized hip drop from a standing baseline
- knee flexion
- hip velocity in normalized units per second
- torso inclination and deviation from the standing baseline
- timestamps and prior phase

The standing baseline updates slowly while the person is confidently upright and still. Phase changes combine depth, knee flexion, velocity, direction, the prior phase, and elapsed-time persistence. Once depth and flexion qualify, a clear reversal can begin ascent immediately. A bottom hold, a shallow bounce, or an interrupted movement cannot complete a rep without a qualifying return to standing. Completed `SquatRepMetrics` contain timestamps, duration, maximum normalized depth, maximum knee flexion, maximum torso deviation, and descent/ascent durations.

## Visual posture evaluation

`SquatPostureEvaluator` is separate from drawing and returns at most one `VisualCue`. It requires all selected-side landmarks to remain reliable.

Shallow depth is considered only when a descent stalls or reverses after meaningful movement, with normalized hip drop from 0.08 to below 0.20 leg lengths. Evidence first paints hip/thigh amber. After 250 ms it paints only the hip-to-knee region red, anchors a downward arrow at the hip, and creates a translucent green hip target calculated from the user's leg length and current depth.

Torso evaluation is phase aware. At standing it uses absolute torso inclination; during descent, bottom, and ascent it uses deviation from the person's standing baseline. Amber begins at 30 degrees. Evidence at 40 degrees for 250 ms produces red on shoulder-to-hip only. Clearing requires 200 ms of good evidence. The primary correction ranking is confirmed depth, confirmed torso, developing depth, then developing torso.

Push-up retains its side-view hip/body-line correction and selected elbow cue. Red push-up cues still require repeated evidence.

## Deadlift and bench press

Both lifts are available in Quick Analyze and Workout Mode. They show an amber cue when a fault first appears and turn the affected segment red after 200 ms of sustained evidence.

- **Deadlift.** Start upright and side-on so the app can sample the back outline. During the hip hinge, the app compares the visible mid-back outline with that baseline and marks the shoulder-to-hip segment red when it sees sustained rounding. Clothing, occlusion, and camera angle can affect this estimate. [ACE deadlift technique](https://www.acefitness.org/continuing-education/certified/december-2024/8762/the-ace-do-it-better-series-the-deadlift/)
- **Bench press.** Use a raised camera angle from the foot of the bench with both arms and hips visible. The app projects each upper arm into the torso plane and highlights the flared elbow while the arm is bent. The screen also gives spotter, rack safety, and pain guidance. [Bench press shoulder-load study](https://www.frontiersin.org/journals/physiology/articles/10.3389/fphys.2024.1393235/full) · [NSCA bench press spotting guidance](https://www.nsca.com/contentassets/116c55d64e1343d2b264e05aaf158a91/basics_of_strength_and_conditioning_manual.pdf#page=31)

The angle and contour thresholds are prototype heuristics. These cues estimate visible form, and muscle strain and injury require assessment beyond camera data.

## Rendering and performance

`SkeletonOverlay` receives structured joint, connection, direction, and target data. Red bones are dashed, incorrect joints include an X, warnings include a triangle, arrows show direction, and targets are translucent green. Unmeasured segments stay neutral. The overlay reuses Paint objects and bounded landmark filters. Camera conversion and MediaPipe work stay off the main thread. Frame geometry and temporal histories are bounded.

## Thresholds requiring phone tuning

The four-body-length outlier speed, 0.20 squat depth, 30/40 degree torso boundaries, 250 ms activation, and 200 ms clearing need recorded-sequence and real-person validation.

## Real phone acceptance plan

Use a rear camera in landscape or portrait with the full side silhouette visible. Record expected and observed results for both left and right sides.

| Scenario | Expected behavior |
|---|---|
| Person near the frame edge or changing distance | The guide stays hidden and scoring continues while the necessary joints remain reliable. |
| Persistent loss of a required joint | The HUD names the missing part after 500 ms. Visible joints remain on screen. |
| Initial detection | The setup card lists any missing coaching landmarks and collapses after the full set is visible and stable. |
| Brief confidence loss | The HUD suppresses missing-part prompts during the grace period. |
| Longer loss | The HUD indicates that the camera has lost the person. The guide stays hidden. |
| Stand still for 10 s | Stable baseline and zero reps. |
| One slow complete squat | Ordered phases and exactly one rep. |
| Five normal complete squats | Exactly five reps with one metrics record each. |
| Fast squat | No phase leap or duplicate rep; inspect whether filtering adds unacceptable lag. |
| Shallow squat and reverse | Hip/thigh amber then red with downward arrow and body-relative target; no valid full rep. |
| Bottom hold | BOTTOM remains stable and adds no rep until ascent completes. |
| Partial bounce | No valid rep. |
| Persistent excessive torso deviation | Torso alone becomes amber then red; one anomalous frame does not warn. |
| Leave frame during a squat | Evaluation pauses, warnings clear, and no rep completes across a long gap. |
| Re-enter quickly | Safe phase recovery without velocity spike. |
| Re-enter after long loss | Tracking resumes when the necessary landmarks return. |

For each clip compare overlay coordinates to the preview at device rotations and aspect ratios. Export MediaPipe landmarks with timestamps for deterministic replay tests before tuning thresholds.

## Next work after squat validation

Collect labeled phone sequences for good, shallow, fast, occluded, and torso-deviation squats; build a replay fixture; tune thresholds against false positives and missed events; then apply the proven temporal/profile architecture to push-up depth and rep timing. Avoid adding more exercises until squat performance is measured across people, clothing, lighting, camera heights, and device orientations.
