# ebctool

Query and set a few Boox e-ink driver settings through `/dev/ebc` on a rooted Palma 1 (Boox 4.0.2). Only an allowlist of commands and values is accepted.

```bash
NDK=~/path/to/android-sdk/ndk/30.0.16248370
$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android30-clang -O2 -static -o ebctool ebctool.c
adb push ebctool /data/local/tmp/ && adb shell su -c "chmod 755 /data/local/tmp/ebctool"
adb shell su -c "/data/local/tmp/ebctool get regal-supported"
adb shell su -c "/data/local/tmp/ebctool set scheme 4; /data/local/tmp/ebctool set speed 2"   # Ultrafast-style A2
adb shell su -c "/data/local/tmp/ebctool set scheme 2"                                          # back to normal
```

| Name | ioctl | Values |
|---|---|---|
| `scheme` | `0x7006` | 2 normal, 4 A2/speed. **3 (handwrite) is refused on purpose**: it stops normal display commits |
| `speed` | `0x7024` | 0 Balanced, 1 Fast, 2 Ultrafast (A2 cut-frame count; only matters in scheme 4) |
| `regal` | `0x700a` | 0/1 |
| `regal-supported` | `0x7009` | read (always 1 on this kernel) |
| `debounce` | `0x7310` | read (TCON debounce parameter) |

Boox's SurfaceFlinger also sends these, so it may override your setting at the next app switch or mode change. Check `dmesg | grep -E 'cut_frame_num|upd scheme'` to see what the kernel applied.
