# How Boox's software works on the Palma 1

Observations from a rooted Palma 1 (Boox 4.0.2, Android 11). They come from reading the device and studying Boox's binaries locally for interoperability. No Boox code is reproduced here.

## E-ink refresh path

```
App (bundles the Onyx SDK; reaches the framework only by reflection)
  │  SDK picks its Snapdragon backend from ro.board.platform=bengal
  ▼
Framework (framework.jar)
  android.view.View / ViewRootImpl (Boox-modified): per-view update mode, dirty rects → {l,t,r,b,mode}
  android.onyx.ViewUpdateHelper, EInkHelper: global modes via custom SurfaceFlinger binder codes
  android.onyx.hardware.DeviceController: NOT e-ink — wraps onyx_device_service (lights, VCOM, touch power, config)
  │
  ├─ per frame: Surface.addEpdc → libgui EpdcWrapper, carried inside the queueBuffer Parcel
  └─ global: ~108 custom binder transaction codes sent straight to the SurfaceFlinger service
  ▼
system_server
  onyx_device_service  (android.onyx.services.IOnyxDeviceService, 59 methods)
  oec_service          (android.onyx.optimization.IOECService, 66 methods) — per-app "EAC" config;
                        re-applies the app's refresh mode on every activity resume
  ▼
SurfaceFlinger (Boox-modified libsurfaceflinger.so)
  EpdcManager merges regions by mode, dithers, debounces; only process holding /dev/ebc
  ▼
Vendor composer (vendor.qti.hardware.display.composer-service + libsdedrm.so)
  receives the EPDC list as a composer command, commits it through DRM plane properties
  ▼
Kernel: Onyx software EPDC (CONFIG_FB_ONYX_SOFTWARE_EPDC_SDM662_PERF), /dev/ebc (misc 10:61),
        module onyxdsi, Lattice TCON firmware, waveform /waveform/eink_waveform.wbf
```

Refresh-mode values seen in both the per-app path and the `/dev/ebc` mode ioctl: normal 5, speed 2305, A2 2308, regal 6, X 16777220. (The Note5 project reports the same values.)

Per-app refresh settings ("EAC") live in `/onyxconfig/eac_config` (partition `onyxconfig`) and in `oec_service`.

Front light: `/sys/class/backlight/onyx_bl_br` (brightness) and `onyx_bl_ct` (colour temperature).

## Sleep screen

- **Owner:** the launcher `com.onyx`. It runs as the system user and is registered as the doze component (`settings global custom_doze_component = com.onyx/.common.dream.OnyxDaydreamService`).
- **Styles:** image, clock (including desk clock), poem, word, calendar.
- **Active style:** stored in the launcher's MMKV store `/data/data/com.onyx/files/mmkv/KCB`, key `key_applied_dream`. Each style has a JSON config under `dream_<TYPE>`.
- **Custom images:** listed in `/data/data/com.onyx/databases/DreamDatabase.db`, table `ImageModel`.
- **Defaults:** `/system/media/standby-1.png`, `standby-2.png`, `shutdown-default.png`. A custom shutdown image goes to `/data/local/assets/images/shutdown.png`. Note that `/data/local/assets` is world-writable (mode 777).

## Apps and signing

- `com.onyx` (launcher, settings, sleep screen) and `com.onyx.android.ksync` use `sharedUserId android.uid.system` with Boox's platform key.
- NeoReader, floatingbutton, dict and the other Boox apps are ordinary apps signed with a separate Boox app key.
- Boox's launcher **auto-freezes** newly installed apps (it disables them shortly after you leave them). Exclude root tools from freezing.

## Network hosts

See [guide 2](../guides/02-debloat-and-block.md) for the blocked list.

Compiled into the Onyx SDK, and so present in every Boox app:
- Boox cloud: `send2boox.com`, `cb.boox.com`, `eur.boox.com`, `push.boox.com`, `data.boox.com`, `index1–5.boox.com`
- Logging: `log.boox.com`, `en-log.boox.com`
- Tencent analytics: `mta.qq.com`, `pingma.qq.com`
- Aliyun storage (OSS)
- WeChat login

Seen in use on a device:
- The launcher checks `firmware-us.boox.com` for updates.
- ksync uses Google sign-in and Drive APIs.
- The Boox keyboard (Kime) keeps URLs you type in its own data.

A UDP socket on `0.0.0.0:8080` is owned by the system user. Which process owns it hasn't been settled.
