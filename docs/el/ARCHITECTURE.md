# EL — Architecture Assessment and Implementation Plan

EL is the optional autonomous DJ / radio feature **inside** Ensemble C⁰. It is not C⁰'s general
recommendation system. C⁰ keeps its own discovery, browsing, search, library, playback and
general recommendation (YouRadio). Zeek keeps its own DJ sequencing feature. EL has its own
recommendation logic, session state, queue policy, discovery control and DJ voice timing.

## 1. What already exists in the repository (inspection findings)

| Area | Existing component (paths under `base/`) | How EL uses it |
|---|---|---|
| App architecture | Android app module `:app` (`app/src/main/java/com/music/spotui`) plus pure-Kotlin JVM modules `:automix`, `:catalog`, `:extensions`, `:zeek-voice`, etc. (`settings.gradle.kts`) | EL adds its own pure-Kotlin JVM module `:el` and a thin app adapter |
| Playback facade | `app/.../di/SongPlayer.kt`, `LocalPlayer.kt`, `CurrentSongState.kt` | Shared player. EL never re-implements playback; `ElController` applies its committed queue through `SongPlayer` |
| Queue mechanics | `di/LocalQueueOrder.kt` (manual "Next in queue" before "Next from"), `di/SpotifyQueueReplace.kt` (batched `playNext`/`addToQueue`), `ui/components/SongQueue.kt`, `ui/screens/QueueScreen.kt` | Untouched. EL's own queue categories and priority live in `:el` `QueueEngine`; app layer inserts EL entries with `next = true` ahead of manual entries and never clears manual entries |
| C⁰ general recommendation | `youradio/RecommendationScoringEngine.kt`, `RadioQueueManager.kt`, `TasteProfileManager.kt`, `FeedbackProcessor.kt`, `YouRadioController.kt`, `YouRadioScreen.kt` | **Not modified and not used by EL's scoring.** EL only stops YouRadio when EL starts, because both use the shared player |
| Zeek DJ | `zeek/ZeekViewModel.kt`, `ZeekDjReplenisher.kt`, `ZeekDiscovery.kt`, `automix/DjSetPlanner.kt` | **Not used by EL's recommendation loop.** EL stops Zeek when EL starts. The pre-existing `Routes.Zeek` / `Routes.YouRadio` routes pointed at `ElRadioScreen`; they are restored to `ZeekScreen`/`YouRadioScreen` so EL no longer takes over those features |
| Library / metadata | `data/entity/SongsModel.kt`, `data/local/ListenHistory.kt`, `data/local/TrackIdentityResolver.kt`, `youradio/EnsembleProviderAdapter.kt` (provider data access only) | `ElCandidates` adapts library/catalogue candidates into `ElTrack`; `ElController` seeds EL play history from `ListenHistory` |
| Audio metadata | `zeek/ZeekTempo.kt` (cached BPM, key, energy, valence, acousticness, danceability, instrumentalness from catalogue providers), `automix` local analysis | EL maps cached features to `ElSonicProfile` with explicit confidence; unknown values stay null (neutral), never guessed |
| Persistence | `data/SafeWrite.kt` (`writeTextSafely`), `youradio/YouRadioStore.kt`, SharedPreferences | EL has its own `ElStore` writing `filesDir/el/state.json` with `writeTextSafely`. No shared file with YouRadio |
| Navigation | `ui/navigation/Routes.kt`, `ui/navigation/MyNavHost.kt` | `Routes.El` opens EL; Zeek and YouRadio routes restored to their own screens |
| Existing EL stub | `el/ElEngine.kt`, `el/ElModels.kt`, `el/ElRadioScreen.kt` | The old stub engine was not wired to any controller and the screen called `ZeekViewModel`. The screen now talks to `ElController`; the stub engine file is left untouched and unused (kept to avoid deleting existing code without a migration decision) |

### Potential conflicts found and handled

1. **`ElRadioScreen` was driving Zeek via `ZeekViewModel.startDjMode` / `mixItUp`**, which merged EL's UI with Zeek's behavior. The screen now calls `ElController` only.
2. **Zeek and YouRadio routes both rendered `ElRadioScreen`**, making EL look like C⁰'s recommendation feature. Routes restored to their real screens.
3. **Shared player**: EL, Zeek and YouRadio all control `SongPlayer`. EL stops the other two when it activates (mutual exclusion at playback, not shared recommendation logic).
4. **Manual queue entries**: C⁰'s player has no "EL" tag. EL tracks its own injected IDs and never removes manual entries. Before each refill, the app adapter reads the shared player's upcoming tracks, filters out EL IDs and passes the rest as EL's manual category, so EL avoids duplicates and can put its picks ahead of them.
5. **Existing `Routes` labels** for `El` and `Zeek` both use the DJ icon/label. Not changed here because it affects navigation design beyond EL.

## 2. EL logical components mapped to files

All EL logic is in the isolated module `base/el/src/main/kotlin/app/ensemble/el/`. It depends only on
the Kotlin standard library and never imports YouRadio, Zeek, AutoMix or Android classes.

| Spec component | File | Responsibility |
|---|---|---|
| Models | `ElModels.kt` | Track-level model, nullable sonic profile with confidence, weights, taste/session/queue state, persisted state |
| Session Orchestrator | `SessionOrchestrator.kt` | Central coordination: activate/deactivate, session start/restore, slider changes, feedback, role choice, replenish, DJ commentary timing, snapshot/restore |
| Taste Engine | `TasteEngine.kt` | Long-term track-level preferences, explicit vs inferred separation, sonic preference fit, bounded maps, time decay, repeated-evidence thresholds |
| Discovery Engine | `DiscoveryEngine.kt` | Novelty 0..1, track-level discovery categories, adjacency through genre tokens/sonic bridges, slider soft target and gate |
| Familiarity Engine | `FamiliarityEngine.kt` | Flexible 5–7 anchor cadence adapted to slider and played count, anchor eligibility, familiarity reward |
| Sonic Engine | `SonicEngine.kt` | BPM (half/double-time, confidence-blended), Camelot harmonic compatibility, energy/mood/genre/instrumentation/vocal/rhythm/production similarity and transition compatibility with controlled drift |
| Dopamine / Fatigue Engine | `FatigueEngine.kt` | Adaptive track/artist cooldowns, genre/texture repetition, favourite recycling, role predictability, queue artist duplication |
| Transition Engine | `TransitionEngine.kt` | Pairwise transition evaluation after a preceding track with explainable notes |
| Session Engine | `SessionEngine.kt` | Short-term direction, rolling energy, recent tracks/artists/skips, exploration tendency; never writes long-term taste |
| Feedback Engine | `FeedbackEngine.kt` | Contextual skip classification (early/late/partial/complete), explicit vs implicit weighting, separate short/long-term updates |
| Recommendation Pipeline | `RecommendationPipeline.kt` | Filtering pipeline, distinct scoring components, slider-adjusted weights, confidence-aware scoring, shortlist and weighted selection |
| Queue Engine | `QueueEngine.kt` | EL-first playback order while active, manual-first when inactive, duplicate prevention, manual preservation, incremental horizon helpers |
| DJ Voice Engine | `DjVoiceEngine.kt` | Occasional restrained commentary every 3–5 songs, adaptive interval, line dedupe, independent enabled/volume settings |
| App persistence | `app/.../el/ElStore.kt` | Atomic JSON persistence of EL's own state under `filesDir/el/` |
| App candidate adapter | `app/.../el/ElCandidates.kt` | Maps existing C⁰ sources/metadata into `ElTrack`; adapts current song |
| App controller | `app/.../el/ElController.kt` | Lifecycle, playback observation, feedback, queue application to `SongPlayer`, playlist saving via existing `SpotifySync` |
| App UI | `app/.../el/ElRadioScreen.kt` | Now Playing, EL identity, direction/BPM/reason, discovery slider, DJ voice controls, like/dislike, Up Next with EL/Manual labels, reasons and BPM |

## 3. Scoring model and pipeline

Baseline weights (configurable in `ElWeights`):

| Component | Baseline | Distinct signal |
|---|---|---|
| Taste compatibility | 25% | Track-level explicit/inferred affinity, artist affinity, genre/subgenre affinity |
| Sonic compatibility | 20% | Listener's established sonic preferences (BPM, energy, mood, instrumentation, vocal, rhythm, production) |
| Session compatibility | 15% | Rolling session energy, direction genres, recent sonic centroid, recent skips |
| Discovery / novelty | 15% | Novelty vs role target and discovery category fit |
| Transition compatibility | 10% | Pairwise with the preceding/planned track |
| Familiarity / reward | 10% | Anchor reward and favourite return value |
| Fatigue / repetition | 5% | Cooldowns, artist/genre/texture repetition, favourite recycling |

Pipeline steps in `RecommendationPipeline`: collect → filter unavailable → exclude explicit dislikes
→ exclude current, queue duplicates and the last two played → apply discovery gate → score all
components → shortlist strong candidates → weighted selection with controlled variation (softmax
over the shortlist only, so randomness never picks a weak recommendation) → commit into EL queue →
playback observation → feedback/model updates.

The discovery slider (0..100) scales discovery and familiarity contributions and the permitted
sonic drift in transition compatibility. It is not a literal percentage of unfamiliar tracks. It
marks `pendingReassessment`, and the next `replenish` rebuilds only EL's upcoming block; the current
track is untouched.

Missing metadata: every sonic attribute is nullable. Unknown dimensions are skipped and the
component is blended toward neutral with its confidence, with a note (for example "No sonic
metadata yet — neutral sonic similarity"). `ElScoreComponents.confidence` reports how much data
supported the score, and reasons remain available.

## 4. Reliability, memory and performance

- Pure in-memory computation on metadata; no cloud inference in the recommendation loop.
- Prepared horizon of 3 tracks, replenish threshold 2; incremental refills preserve existing EL
  order. Candidate scoring capped at 2500 per request.
- Long-term maps bounded (tracks 800, artists 400, genres 200), counts bounded, session recent
  list bounded (20), selection memory bounded (20), voice line memory bounded (8).
- Missing/unplayable candidates are filtered; a failed provider source is skipped without failing
  the refill; no suitable candidate keeps existing EL entries rather than leaving a hole; state is
  restored from `ElStore` on start.
- No playback interruption from slider/feedback/queue updates; EL's queue is applied ahead of
  manual entries while active and removed on deactivation, leaving the manual queue intact.
- The core queue policy is unit tested. The app adapter's actual interaction with `SongPlayer`
  (asynchronous removal and `queueSongs(next = true)`) needs device verification because this
  environment has no Android SDK/build.

## 5. Tests (`base/el/src/test/kotlin/app/ensemble/el/ElSystemTest.kt`)

17 tests cover the 16 required areas plus DJ voice:

1. Track-level preference scoring (same artist, different track)
2. Slider behaviour and non-literal percentage; reassessment flag, no interruption
3. Favourite-anchor cadence (gaps 5–7, bounded frequency)
4. Adaptive track/artist cooldowns and rediscovery
5. Controlled genre drift, adjacent vs adventurous gating, compatibility beats genre label
6. BPM half/double-time and Camelot harmonic compatibility, missing/low-confidence data
7. Session continuity and session/taste separation
8. Explicit dislikes (hard exclusion, stronger than skips, manual entry preserved)
9. Contextual skip interpretation and repeated-evidence rule
10. Queue injection priority (EL before manual, no duplicates)
11. Manual queue preservation
12. Dynamic incremental replenishment and reassessment
13. Activation/deactivation, manual-first restoration, snapshot/restore
14. Isolation from C⁰ general recommendation systems (source guard + pure queue policy)
15. Low-memory performance (bounded maps/buffers, scoring 2500 candidates)
16. Missing/incomplete metadata (neutral, confidence-aware, explainable)
17. DJ voice cadence 3–5 songs and independent enabled/volume settings

## 6. Proposed implementation plan (phases)

**Phase 1 — isolated recommendation core (done, tested).** Pure `:el` module: models, taste,
discovery, sonic, fatigue, transition, session, feedback, pipeline, queue, DJ voice, orchestrator,
17 unit tests passing.

**Phase 2 — app integration (implemented, not build-verified here).** `ElStore`, `ElCandidates`,
`ElController`, `ElRadioScreen` wiring, route restoration. Needs an Android build and on-device
check of queue insertion order, track changes, persistence and audio.

**Phase 3 — device verification and tuning.** Build the app on a machine with Android SDK, verify
EL queue priority over manual entries on both LocalPlayer and Spotify paths, verify no playback gap
at the horizon boundary, measure 30–60 s next-track buffering, tune `preparedHorizon` /
`replenishThreshold` and weights on target low-end Android devices.

**Phase 4 — voice audio and richer local analysis.** Connect `ElCommentaryPrompt` output to the
existing voice subsystem (`:zeek-voice` TTS) with EL's independent volume, or keep the current text
display if voice is disabled. Optionally fill more `ElSonicProfile` dimensions from local AutoMix
analysis for local files; local-file candidates currently come from the shared player, while
catalogue candidates come from C⁰ providers.

**Phase 5 — optional UI polish.** Playlist saving button surface, richer reason display, and
cleanup/removal of the old unused `ElEngine.kt` stub after confirming nothing else references it.
