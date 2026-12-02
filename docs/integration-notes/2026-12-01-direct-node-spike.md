# 直跑 spike:musl Node 在 Android 上无 PRoot 运行

日期:2026-12-01 · 设备:HUAWEI NCO-AL00(Android 12 / arm64-v8a,未 root)

## 结论

**Go。** musl 版 Node 可以不经过 PRoot 直接在 Android 上跑:用 Alpine rootfs 里的 musl loader 显式加载 `bin/node`,把 `libgcc_s.so.1` / `libstdc++.so.6` 放进 `LD_LIBRARY_PATH` 即可。

## 现场步骤

```sh
# 1) 从 app 私有 rootfs 取 musl 运行时(3 个文件,约 3.6MB)
adb exec-out run-as com.meixu6693.dshdeck cat files/sandbox/rootfs/lib/ld-musl-aarch64.so.1 > ld-musl-aarch64.so.1
adb exec-out run-as com.meixu6693.dshdeck cat files/sandbox/rootfs/usr/lib/libgcc_s.so.1 > libgcc_s.so.1
adb exec-out run-as com.meixu6693.dshdeck cat files/sandbox/rootfs/usr/lib/libstdc++.so.6 > libstdc++.so.6
adb push ld-musl-aarch64.so.1 libgcc_s.so.1 libstdc++.so.6 node /data/local/tmp/
adb shell chmod 755 /data/local/tmp/ld-musl-aarch64.so.1 /data/local/tmp/node

# 2) 直接跑(没有 proot、没有 ptrace)
adb shell 'LD_LIBRARY_PATH=/data/local/tmp /data/local/tmp/ld-musl-aarch64.so.1 /data/local/tmp/node -e "console.log(process.version)"'
```

## 实测输出

```
node v24.22.3 arm64
sh: sh-ok | 2000          # spawn /system/bin/sh 正常
nested: 42                # 嵌套 spawn 第二个 node 正常
```

关键点: **嵌套 spawn 不再杀 tracee**,因为整条链上已经没有 ptrace。这正是 PRoot 方案下 `HANDOFF-android-search.md` 记录的那类事故。

## 对方案的影响

- DeckExec 的「直跑」= `ld-musl + LD_LIBRARY_PATH`,不需要 mount namespace,也不需要 root;
- 只有 musl loader + 两个 lib 需要随运行时一起落盘(约 3.6MB),rootfs 只剩 rg/git 等工具用途;
- `process.execPath` 会指向 loader,spawn 自身时要拼 `loader + node`,P1 的 provider 需要处理这一点。

## 未验证

- 完整的 dsh host(含 native addon、pty、终端)在直跑模式下未跑;
- Android 13+ 的 W^X / 16KB page 限制未测。
