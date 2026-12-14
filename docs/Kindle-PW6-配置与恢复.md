# Kindle PW6 配置与恢复

本页记录 Paperwhite 第 12 代（PW6）、固件 `5.19.3.0.1` 上实测的原生阅读器方案。Kindle 已越狱，接收程序和映射器从用户存储手动启动。已配对过、只是 Kindle 完整重启，直接看[重启后恢复](#重启后恢复已配对的-kindle)。

**关于该固件。** 同机型和固件有使用上游「Install/update everything」和管理界面后白屏重启的报告。此处沿用本机实测的命令行方案，先确认 Jobman 的 USB SSH 可用，再将发行文件放入 `/mnt/us` 手动启动。 [上游问题 #226](https://github.com/zampierilucas/kindle-hid-passthrough/issues/226) · [KindleModding 恢复说明](https://kindlemodding.org/recovery/)

## 建立 Windows USB SSH 连接

1. 在已越狱的 Kindle 安装并启动 Jobman。若已装好 KPM，可在 Kindle 搜索栏依次输入 `;kpm update` 和 `;kpm install jobman`。安装完成后回 Kindle 主屏幕或书库找 Jobman 启动项，打开其界面，开启 **USB SSH**。普通 USB 文件传输模式与 USB 网卡模式可以在 Jobman 中切换。 [Jobman 安装说明](https://github.com/KindleTweaks/jobman#installation)
2. 用支持数据的 USB 线连接电脑。在 Windows 按 **Win + R**，输入 `ncpa.cpl` 打开「网络连接」。找插入 Kindle 并开启 USB SSH 后新出现的以太网适配器。名称可能是 RNDIS、USB Ethernet 或一个编号的「以太网」。不确定时，可拔插 Kindle 对比，也可在 PowerShell 运行 `Get-NetAdapter`。
3. 若「网络连接」没出现新网卡，在 Windows「设备管理器」查看新出现的 USB 设备、COM 端口或带黄叹号的设备。先确认 Jobman 的 USB SSH 已开启、线缆支持数据，再检查 Windows 是否为该设备加载了匹配的 RNDIS 网卡驱动。不同 Windows 版本下驱动列表的名称可能不同。以设备管理器中识别出的设备及其硬件 ID 为准。 [Kindle USBNetwork 的 Windows 连接说明](https://wiki.mobileread.com/wiki/USBNetwork)
4. 右键这个 Kindle 新网卡 →「属性」→「Internet 协议版本 4 (TCP/IPv4)」→「属性」。地址填 `192.168.15.201`，子网掩码填 `255.255.255.0`，默认网关和 DNS 留空。配置完成后打开 **Windows PowerShell**，测试端口并登录。

```powershell
Test-NetConnection 192.168.15.244 -Port 22
ssh root@192.168.15.244
```

端口检查应显示 `TcpTestSucceeded : True`。首次 SSH 连接，请确认目标为刚接入的 Kindle，并核对主机指纹后接受。交互式提示出现时，在终端输入 Jobman 上显示的 SSH 密码并回车，输入时屏幕不会显示字符。看到 Kindle 命令提示符后，后续标注为 `sh` 的代码应在 Kindle 的 SSH 会话里执行。 [Jobman USB SSH](https://github.com/KindleTweaks/jobman) · [KindleModding USB SSH 地址](https://kindlemodding.org/recovery/#notes)

## 把工具放到 Kindle 用户存储

如果两套文件已经在 `/mnt/us`，保留现有文件、配对记录和 `spen.ini`，可跳过传输。

1. 在 Windows 下载 [HID Passthrough v3.21.1](https://github.com/zampierilucas/kindle-hid-passthrough/releases/tag/v3.21.1) 的 ARMv7 压缩包 `kindle-hid-passthrough-armv7.tar.xz`，解压到本地文件夹 `kindle_hid_passthrough`。要完整保留其中的 `dist/`、配置与二进制文件。
2. 使用其中随附的 `button-mapper/`（`VERSION` 为 `v1.8.2`），或从 [Button Mapper v1.8.2](https://github.com/zampierilucas/kindle-button-mapper-rs/releases/tag/v1.8.2) 单独下载 ARMv7 发行包。将映射器文件放入另一个名为 `kindle-button-mapper` 的文件夹，其中须含 `kindle-button-mapper` 可执行文件和完整 `scripts/`。
3. 关闭 USB SSH，切换回 Kindle 文件传输模式，在资源管理器中把两个文件夹复制到 Kindle 内部存储根目录。若已经复制到了 `documents`，可用资源管理器把需要的那两个目录移到这个根目录。检查每一级目录名，避免压缩包解开后多嵌一层。
4. 重新开启 USB SSH，登录后检查路径和根分区挂载状态。

```sh
ls -l /mnt/us/kindle_hid_passthrough/kindle-hid-passthrough
ls -l /mnt/us/kindle_hid_passthrough/dist/main.bin
ls -l /mnt/us/kindle-button-mapper/kindle-button-mapper
ls -l /mnt/us/kindle-button-mapper/scripts/kindle.sh
awk '$2 == "/" {print $4}' /proc/mounts
```

上面四个文件都应存在，最后一行的挂载选项应以 `ro` 开头。若发现根分区仍是 `rw`，先确认 Jobman 恢复入口可用，并按恢复文档核对系统状态再继续。Jobman 安装时产生的文件属于 Jobman，工具目录须从上述发行包获得。

## 启动 HID 接收程序

先确认 Kindle 没有另一份 HID Passthrough 在运行。下面的状态命令若已返回当前守护进程信息，可直接使用该实例。

```sh
curl -fsS --max-time 4 http://127.0.0.1:8321/status
```

未运行时，在 Kindle 的 SSH 终端里运行整段启动命令。每次只启动一个实例。

```sh
(
    cd /mnt/us/kindle_hid_passthrough || exit 1
    umask 077
    nohup ./kindle-hid-passthrough --daemon </dev/null >/tmp/kindle-spen-hid.log 2>&1 &
    echo "$!" >/tmp/kindle-spen-hid.pid
)
```

过几秒再次查询 `/status`，或用 `tail -n 30 /tmp/kindle-spen-hid.log` 查看启动过程。保持这个守护进程运行，接下来用它的 Kindle 本机接口完成配对。

## 首次配对三星平板

已保存配对的设备可以跳过本节。PW6 使用的命令行扫描模式可能在日志中发现三星平板，分类却显示 `Phone`，导致键盘列表没有平板。指定实际地址可直接发起 Classic 配对。 [v3.21.1 本地配对接口](https://github.com/zampierilucas/kindle-hid-passthrough/blob/v3.21.1/kindle_hid_passthrough/api_server.py)

1. 在平板「设置 → 关于平板电脑 → 状态信息」查看蓝牙地址，记下六组。确认这是平板本身的蓝牙地址。
2. 打开翻页应用并点「启动蓝牙中转」，等到 HID「已注册」。点「允许 Kindle 发现平板（120 秒）」并确认系统提示。
3. 把命令中的示例地址替换成第 1 步查到的完整地址，再在 **Kindle SSH** 中执行。若平板弹出配对确认，核对设备后允许。

```sh
TABLET_BT_ADDR='00:00:00:00:00:00'
curl -fsS --max-time 4 "http://127.0.0.1:8321/pair?addr=${TABLET_BT_ADDR}&protocol=classic&name=Samsung%20Tablet"
```

4. 等几秒再查询配对结果。平板应用中如果已有 Kindle 条目，必要时点「连接 Kindle PW6」。

```sh
curl -fsS --max-time 4 http://127.0.0.1:8321/pair-status
curl -fsS --max-time 4 http://127.0.0.1:8321/status
```

成功后，配对记录保存在 HID 工具的用户存储目录中。后续重启优先使用此记录；确实丢失时再重新配对。

## 配置并启动原生阅读器映射

1. 平板显示已连接后，在 Kindle 上列出输入设备。序号会随启动变化，用地址确认平板对应的 `uniq`。

```sh
for device in /sys/class/input/event*/device; do
    [ -r "$device/uniq" ] || continue
    uniq="$(cat "$device/uniq")"
    [ -n "$uniq" ] || continue
    printf '%s  %s  %s\n' "$device" "$(cat "$device/name" 2>/dev/null)" "$uniq"
done
```

2. 用工程里的 [spen.ini.example](../kindle/spen.ini.example) 创建 `spen.ini`，将 `00:00:00:00:00:00` 替换为上一步确认的平板 `uniq`。使用纯文本保存，放入 Kindle 的 `/mnt/us/kindle-button-mapper/spen.ini`。若设备上已有工作中的 `spen.ini`，可直接沿用。示例将 `109`（PageDown）绑定到 `next_page_tap`，将 `104`（PageUp）绑定到 `prev_page_tap`，动作为原生阅读器的左右触屏翻页。 [Button Mapper v1.8.2](https://github.com/zampierilucas/kindle-button-mapper-rs/releases/tag/v1.8.2)
3. 确认当前未运行 Button Mapper，再在 Kindle SSH 会话中启动映射器。

```sh
(
    cd /mnt/us/kindle-button-mapper || exit 1
    test -f spen.ini || { echo 'Missing spen.ini'; exit 1; }
    umask 077
    nohup ./kindle-button-mapper /mnt/us/kindle-button-mapper/spen.ini </dev/null >/tmp/kindle-spen-mapper.log 2>&1 &
    echo "$!" >/tmp/kindle-spen-mapper.pid
)
```

4. Kindle 原生阅读器打开一本书停在中间。分别点平板「测试下一页」「测试上一页」。两边确认翻页后，再按 [使用说明书](使用说明书.md#二开始阅读) 测 S Pen。

## 用 S Pen 翻页时 Kindle 仍自动息屏

旧版示例关闭了 Button Mapper 的 `keep_awake`。在 Kindle 的 `/mnt/us/kindle-button-mapper/spen.ini` 里，把 `[settings]` 下的 `keep_awake = false` 改成 `keep_awake = true`，保留原来的 `uniq` 和翻页映射。开启后，Button Mapper 收到按键时最多每分钟刷新一次 Kindle 的休眠计时。设备闲置时仍会按系统的睡眠定时器休眠。 [Button Mapper v1.8.2 源码](https://github.com/zampierilucas/kindle-button-mapper-rs/blob/v1.8.2/src/main.rs#L449-L455)

如果 Button Mapper v1.8.2 正在运行，在 Kindle 的 SSH 会话中执行 `cat /tmp/kindle-spen-mapper.pid` 和 `ps`。确认该 PID 对应正在使用 `spen.ini` 的映射器，再执行以下命令重新加载配置。如果映射器尚未运行，直接按[映射器启动步骤](#配置并启动原生阅读器映射)的第 3 步启动。

```sh
kill -HUP "$(cat /tmp/kindle-spen-mapper.pid)"
tail -n 20 /tmp/kindle-spen-mapper.log
```

运行中的映射器应记录 `Config reloaded in place`。回到 Kindle 的书页，隔几分钟用 S Pen 翻一页，全程只用笔翻页并持续超过原来息屏的时间。翻页后可在映射器日志里查找 `keep-awake: re-armed screensaver idle timer`。如果经常在同一页停留超过十分钟，可在 Kindle「设置 → 设备选项 → 睡眠定时器」里把时长调到 30 分钟或 1 小时（如果菜单提供该选项）。 [Amazon 论坛的菜单说明](https://www.amazonforum.com/s/question/0D5at00000fVeQBCA0/set-my-keys-node-to-shut-off-after-a-period-of-time)

## 重启后恢复已配对的 Kindle

HID 和映射器没有设置为随 Kindle 开机启动。完整重启后，保存在 `/mnt/us` 的文件仍可复用，`/tmp` 中本次运行的 PID 和日志会重新生成。

1. 唤醒 Kindle，打开 Jobman 的 USB SSH，用电脑登录。已设置好 RNDIS IPv4 时直接运行 `ssh root@192.168.15.244`。
2. 按[启动 HID 接收程序](#启动-hid-接收程序)一节启动 HID，然后确认平板中转已启动，等 Kindle 重新连接。必要时点平板的「连接 Kindle PW6」。
3. 配对仍在时直接移到[映射器启动命令](#配置并启动原生阅读器映射)的第 3 步。地址或配对丢失时，才重做配对或更新 `spen.ini`。
4. 确认原生阅读器里两个手动测试都能翻页，再断开终端。两个程序用 `nohup` 启动，正常关闭 SSH 会话不会停止它们。可拔掉数据线继续阅读。

## 核对日志与停止进程

在 Kindle SSH 会话中读取本次运行的日志。

```sh
tail -n 35 /tmp/kindle-spen-hid.log
tail -n 35 /tmp/kindle-spen-mapper.log
```

| 看到的结果 | 下一步 |
| --- | --- |
| HID 日志无连接，平板只有已配对 | 唤醒 Kindle，检查 HID 守护进程，回平板点「连接 Kindle PW6」。 |
| HID 已连接，映射器日志找不到 `KEY_PAGEUP` / `KEY_PAGEDOWN` | 看映射器是否已正常启动，核对 `/sys/class/input/event*/device/uniq` 和 `spen.ini` 的 `uniq`。 |
| 映射器已识别 `104` 和 `109` | 核对日志指向 `prev_page_tap`、`next_page_tap`，并在原生阅读器中间页观察结果。 |
| HID 提示缺少旧机型的 `uinput.ko`，但已出现翻页按键 | PW6 实测的原生方案使用 `*_page_tap`，可以继续按实际书页验证。 |

如需手动停止，先读取 PID 并用 `ps` 核对它们属于本次启动的 HID 和映射器，避免把重启后复用的 PID 当成原进程。确认后再依次停止映射器和 HID。

```sh
cat /tmp/kindle-spen-mapper.pid /tmp/kindle-spen-hid.pid
ps
# 核对上述 PID 与对应进程后执行
kill -TERM "$(cat /tmp/kindle-spen-mapper.pid)"
kill -TERM "$(cat /tmp/kindle-spen-hid.pid)"
```

手动停止后仍可按本页重新启动。配对和映射备份时可保存 `spen.ini`，以及位于 `/mnt/us/kindle_hid_passthrough/` 的配对配置与缓存。配对文件含设备地址和可能的密钥，请仅存于自己的设备或备份位置。
