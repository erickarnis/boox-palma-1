# 2. Debloat and block telemetry

Needs root ([guide 1](01-backup-and-root.md)). Everything here can be undone.

## Disable, don't uninstall

`pm disable-user` hides an app and stops it running, and `pm enable` brings it back.

```bash
adb shell pm disable-user --user 0 com.onyx.android.onyxotaservice   # Boox OTA
adb shell pm disable-user --user 0 com.onyx.igetshop                 # Chinese bookstore (Dedao/JD), with Bugly + Aliyun tracking
adb shell pm disable-user --user 0 com.onyx.android.production.test  # factory test app; has INTERNET and starts at boot
```

Optional, if you don't use them: `com.onyx.aiassistant`, `com.onyx.appmarket`, `com.onyx.easytransfer`, `com.onyx.mail`.

Undo: `adb shell pm enable <package>`.

Leave `com.onyx` (launcher, settings, sleep screen) and `com.onyx.android.ksync` alone. They run as the system user and the device depends on them.

## Block hosts with a Magisk module

[`modules/palma-hosts`](../modules/palma-hosts) overlays `/system/etc/hosts`. It points these hosts to `0.0.0.0` / `::`:

| Host | What it is |
|---|---|
| `log.boox.com`, `en-log.boox.com` | Boox logging/telemetry |
| `mta.qq.com`, `pingma.qq.com` | Tencent analytics |
| `bugly.qq.com`, `android.bugly.qq.com`, `astat.bugly.qcloud.com` | Tencent Bugly crash reporting |
| `adash.man.aliyuncs.com` | Aliyun analytics |
| `firmware-us.boox.com` | Boox OTA check (remove the two lines to allow updates) |

Install from a computer:

```bash
cd modules && COPYFILE_DISABLE=1 tar -cf - palma-hosts | adb shell su -c "'tar -xf - -C /data/adb/modules && chown -R 0:0 /data/adb/modules/palma-hosts'"
adb reboot
adb shell ping -c1 log.boox.com      # resolves to 127.0.0.1 = blocked
```

Or zip the folder's contents (`module.prop` and `system/` at the zip root) and install it from the Magisk app.

Remove: `adb shell su -c "rm -rf /data/adb/modules/palma-hosts"`, then reboot.

Leave `send2boox.com` and `push.boox.com` open if you use BooxDrop / Send2Boox.

## Where the hosts came from

Two sources:
- Hostnames compiled into Boox's apps. Most come from the Onyx SDK that every Boox app bundles.
- Hostnames found in the Boox apps' data and caches on a used device.

A live capture with Wi-Fi on hasn't been done yet, so the list may be incomplete.
