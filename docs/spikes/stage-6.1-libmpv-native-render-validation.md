# Stage 6.1 libmpv native render validation

Date: 2026-06-11

Related:

- `docs/stages/stage-6-mpv-player-backend-plan.md`
- `docs/adr/0016-stage-6-libmpv-spike-render-thread-license-gates.md`
- `docs/adr/0017-stage-6-contract-modeling-after-windows-spike.md`
- `docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`

## Scope

This report replaces the earlier Stage 6.1 spike notes. The previous report is obsolete and must not be used as an implementation source.

Validated platforms:

- Windows: `zhongfly/mpv-winbuild`, `--wid` child-window rendering.
- Android: `media-kit/libmpv-android-video-build`, `full-arm64-v8a` variant.
- Linux: not provided and not tested in Stage 6.

Validated media:

- Emby item: `194319`, Interstellar, local project encrypted Emby server storage.
- Playback position: 21:00 (`start=1260`).
- Playback mode: direct original MKV stream from Emby PlaybackInfo `DirectStreamUrl`; no server subtitle burn-in or subtitle transcode requirement.
- Sensitive values intentionally omitted: no token, no complete playback URL, no raw auth header.

## Native Artifacts

Windows artifacts:

- Source: `zhongfly/mpv-winbuild`
- Release: `2026-06-08-6444c05059`
- `mpv-dev-lgpl-x86_64-20260608-git-6444c05059.7z`
- SHA256: `173FB74BE1B8F0648EF7B557235177CE4A668201001E2AFD053472360F6221F9`
- `mpv-x86_64-20260608-git-6444c05059.7z`
- SHA256: `240E4A49CA8098A6B4DA017740ABB8882A22D566BDEB60A4C09752B3C9C7E478`

Android artifacts:

- Source: `media-kit/libmpv-android-video-build`
- Version: `v1.1.11`
- `default-arm64-v8a-v1.1.11.jar`
- SHA256: `2A906875AF68BE8C98C4A83C236BC24053F46E0ACCF62B115993EF1D740E98CC`
- Result: rejected for Yanamix Emby subtitle matrix because it does not include the PGS decoder.
- `full-arm64-v8a-v1.1.11.jar`
- SHA256: `CDB54C5CF24725623CA717BBBD6D991031D625A377460BD128F19C2DFFE189BD`
- Result: accepted for Stage 6. It contains `ff_pgssub_decoder`, `pgssub`, `hdmv_pgs_subtitle`, and `Configuration: -Dgpl=false`.

Production implication: Android must package the `full-*` media-kit variants for supported ABIs. The default variant is not sufficient because embedded PGS subtitles are part of the required Emby subtitle matrix.

## Emby Playback Decision

The spike must use a high-capability playback profile. A low bitrate or subtitle-incomplete DeviceProfile can make Emby return HLS transcode output and `SubtitleMethod=Encode`, which invalidates native subtitle validation.

Final validation used the PlaybackInfo direct original MKV URL, not the raw filesystem path and not a server subtitle burn-in path.

Required production rule:

- Emby subtitle profiles for libmpv must declare supported matrix formats as native-rendered delivery.
- The mpv profile must not request `Encode` / burn-in for SRT, WebVTT, ASS, SSA, PGS, VobSub, DVD Sub, or DVB Sub.
- If a source has an embedded subtitle track, libmpv is responsible for decoding and rendering it.
- Server transcoding can still be used for video/audio delivery when independently needed, but it must not be required just to render these subtitles.

## Windows Result

Harness:

- Local ignored path: `shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/`
- Entry: `run_wid_spike.ps1`
- Rendering path: AWT heavyweight child window HWND passed to mpv with `--wid`.
- Evidence:
  - `result-hdr-wid.txt`
  - `result-sdr-wid.txt`

HDR passthrough profile:

```text
vo=gpu-next
gpu-api=d3d11
gpu-context=d3d11
hwdec=d3d11va
target-colorspace-hint=yes
hdr-compute-peak=no
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

SDR tone-map profile:

```text
vo=gpu-next
gpu-api=d3d11
gpu-context=d3d11
hwdec=d3d11va
target-prim=bt.709
target-trc=gamma2.2
tone-mapping=bt.2390
tone-mapping-param=0.25
gamut-mapping-mode=perceptual
hdr-compute-peak=yes
hdr-contrast-recovery=0.25
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

Observed evidence:

- `set_option start=1260 code=0`
- `set_option wid=<HWND> code=0`
- HDR: `target-colorspace-hint=yes`, `hdr-compute-peak=no`
- SDR: `target-prim=bt.709`, `target-trc=gamma2.2`, `tone-mapping=bt.2390`, `gamut-mapping-mode=perceptual`
- `VO: [gpu-next] 3840x2160 d3d11[p010]`
- `hwdec-current=d3d11va`
- `video-params/primaries=bt.2020`
- `video-params/gamma=pq`
- `track_count=11`
- selected subtitle: `sid=3`, `hdmv_pgs_subtitle`, `chs&eng`

Manual gate:

- Windows HDR: normal rendering confirmed by user.
- Windows SDR: normal rendering confirmed by user.

Decision: Windows Stage 6 production path uses `--wid`, not libmpv render API.

## Android Result

Harness:

- Local ignored path: `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/`
- Package: `me.paxton.yanamix.mpvspike`
- APK: `build/outputs/apk/debug/YanamixMpvAndroidSpike-debug.apk`
- Evidence:
  - `result-hdr-android.txt`
  - `result-sdr-android.txt`
  - `android-hdr-full-current.png`
  - `android-sdr-full-current.png`

Native setup findings:

- `MediaKitAndroidHelper.setApplicationContextJava(context)` is required.
- `mpv_lavc_set_java_vm(MediaKitAndroidHelperGetJavaVM())` is required.
- Android `--wid` is the Java `Surface` global reference used by media-kit, not an `ANativeWindow*`.
- `libc++_shared.so` must be packaged.
- `surfaceDestroyed` must clear the started state so a recreated surface can bind cleanly.

Android profile adaptation:

The media-kit Android build does not provide `vo=gpu-next`; using it logs `Video output gpu-next not found`. Android validation therefore used the supported Android libmpv path:

```text
vo=gpu
gpu-context=android
opengl-es=yes
force-window=yes
android-surface-size=<surface-size>
hwdec=mediacodec-copy
```

HDR requested options:

```text
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
target-colorspace-hint=yes
hdr-compute-peak=no
```

SDR requested options:

```text
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
target-prim=bt.709
target-trc=gamma2.2
tone-mapping=bt.2390
tone-mapping-param=0.25
gamut-mapping-mode=perceptual
hdr-compute-peak=yes
hdr-contrast-recovery=0.25
```

Android option support notes:

- `sub-hdr-peak=sdr` returned `code=-5`.
- `image-subs-hdr-peak=sdr` returned `code=-5`.
- `target-colorspace-hint=yes` returned `code=-5`.
- SDR tone-map options returned `code=0` in the tested full variant.

These unsupported HDR subtitle options are not treated as a subtitle decoding failure. The actual subtitle issue was the missing PGS decoder in the default media-kit variant; switching to the full variant fixed it.

Default variant failure:

- Video rendered after JNI/surface fixes.
- PGS subtitle did not render.
- Log evidence: `Could not find subtitle decoder for format 'hdmv_pgs_subtitle'`.

Full variant success:

- HDR evidence:
  - `spike=stage-6.1-android profile=hdr`
  - `set_option start=1260 code=0`
  - `set_option wid=<SurfaceRef> code=0`
  - `set_option vo=gpu code=0`
  - `set_option gpu-context=android code=0`
  - `set_option hwdec=mediacodec-copy code=0`
  - selected subtitle: `sid=3`, `hdmv_pgs_subtitle`, `chs&eng`
  - `file-loaded sid=3`
  - `VO: [gpu] 3840x2160 nv12`
  - `video-params/primaries=bt.2020`
  - `video-params/gamma=pq`
  - no `Could not find subtitle decoder` entry
  - user confirmed subtitles visible
- SDR evidence:
  - `spike=stage-6.1-android profile=sdr`
  - `set_option target-prim=bt.709 code=0`
  - `set_option target-trc=gamma2.2 code=0`
  - `set_option tone-mapping=bt.2390 code=0`
  - `set_option tone-mapping-param=0.25 code=0`
  - `set_option gamut-mapping-mode=perceptual code=0`
  - `set_option hdr-compute-peak=yes code=0`
  - `set_option hdr-contrast-recovery=0.25 code=0`
  - selected subtitle: `sid=3`, `hdmv_pgs_subtitle`, `chs&eng`
  - `file-loaded sid=3`
  - `VO: [gpu] 3840x2160 nv12`
  - no `Could not find subtitle decoder` entry
  - user confirmed SDR normal

Decision: Android Stage 6 requires media-kit `full-*` artifacts so libmpv can render embedded image subtitles natively.

## Go / No-Go

Decision: Go for Windows and Android Stage 6.1 native validation with the constraints below.

Constraints:

- Windows production rendering path is `--wid`.
- Android production artifact must be media-kit `full-*`, not `default-*`.
- Linux remains not provided and not tested in Stage 6.
- Android does not use Windows `gpu-next` / D3D11 profiles; it uses `vo=gpu`, `gpu-context=android`, Java `Surface` `--wid`, and `mediacodec-copy`.
- Windows HDR/SDR profiles above are validated only for Windows.
- Android HDR subtitle peak options are unsupported in the tested build; do not claim they are effective on Android.
- Emby DeviceProfile must not ask the server to burn in or transcode subtitles from the required libmpv subtitle matrix.

## Production Impact

Code and contract updates must reflect:

- `MpvNativeArtifact.MediaKitLibmpvAndroidVideoBuildLgplFull` for Android.
- `MpvDesktopRenderBinding.WindowId` for Windows.
- `PlayerSurfaceHost.DesktopChildWindow` and `PlayerRenderPath.DesktopChildWindow` for Windows mpv.
- `PlayerSurfaceHost.AndroidSurface` and `PlayerRenderPath.PlatformSurface` for Android mpv.
- Subtitle capability profiles include native embedded rendering for SRT, WebVTT, ASS, SSA, PGS, VobSub, DVD Sub, and DVB Sub.
- The mpv playback profile must not emit `BurnInRequired` for the Emby subtitle matrix.

## Evidence Files

Local ignored evidence:

- `shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-hdr-wid.txt`
- `shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-sdr-wid.txt`
- `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-hdr-android.txt`
- `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-sdr-android.txt`
- `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/android-hdr-full-current.png`
- `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/android-sdr-full-current.png`
