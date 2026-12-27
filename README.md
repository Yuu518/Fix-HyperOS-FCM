# Fix-HyperOS-FCM

优化 HyperOS 国行的 FCM 解冻、广播投递和划卡后冷启动，并在通知静音更新时保留状态栏图标和亮屏锁屏通知的 LSPosed 模块。

- 作用域：系统框架（`system`）和系统界面（`com.android.systemui`）
- Xposed API：libxposed 102，支持热重载（更新模块后不必重启）
- 系统框架已验证环境：HyperOS OS4.0.0.43.XPBCNXM（Android 17）、LSPosed v2.2.1

## 移除的限制

以下限制都在 `system_server` 的 `com.miui.server.greeze` 中，国际版没有或默认放行：

| 方法 | 国行行为 | 模块处理 |
|------|----------|----------|
| `GreezeManagerService.isAllowBroadcast` | 熄屏时发给被冻结应用的 `c2dm.intent.RECEIVE` 被拒，应用不会被解冻 | 对 FCM 推送和 GCM 连接广播放行 |
| `GreezeManagerService.triggerGMSLimitAction` | 熄屏后把 GMS 移出白名单并冻结 | 不执行 |
| `AurogonImmobulusMode.triggerQuickFreeze` | GMS 被解冻后熄屏 5 秒再次冻结 | 对 GMS 跳过 |
| `GreezeManagerService.updateGmsNetStatus` | 省电与电池探测到 Google 不可达时启用 GMS 限制 | 始终按「不限制」处理 |
| `DomesticPolicyManager.deferBroadcast` | 熄屏时延迟 GCM 心跳、重连、连接状态广播 | 不再延迟 |
| `power.ListAppsManager.isInCloudWhiteList` | 熄屏且未充电时，电源管理策略可将 GMS 列为冻结对象 | 仅对 GMS 返回白名单命中，不修改系统名单 |

## 划卡清理和 FCM 冷启动

系统框架部分按 HyperOS OS4.0.8.0.XPBCNXM 的系统服务实现适配。模块通过包管理器检查当前用户下的第三方应用，要求应用已启动过、仍可用、已获通知权限，且具有受 `com.google.android.c2dm.permission.SEND` 保护的有效推送接收器和已启用的 Firebase 消息服务。组件声明只能说明应用具备接收能力，无法确认 FCM 注册状态。

- 单独划掉最近任务时，按本次划卡的用户和目标包判断保护范围。主进程、同包子进程和系统确认归属的隔离进程仍可被清理，但不会因清理这些进程而强行停止整个应用。一键清理和用户主动强行停止保持原样。
- 对未获自启动许可的匹配应用，跳过 HyperOS 对主进程的预测性预启动，避免预启动缓存进程收到推送后被系统拒绝发布通知。应用正常打开和 FCM 广播启动仍走原有流程。关闭预测性预启动可能减少启动加速。
- 划卡保护和预启动判断仅处理 UID 能唯一对应到一个包的应用。划卡结束后立即释放本次判断所用的进程信息。
- 只有同一用户下由 Google Play 服务发往指定应用的 `com.google.android.c2dm.intent.RECEIVE` 广播，才可在通过系统唤醒规则后获得本次自启动许可。模块不修改自启动名单，不清除停止状态，不重发广播。
- 其他模块和系统策略仍可拒绝启动。模块不依赖 NoActive，也不改变它的自启动限制。

## 通知显示

系统界面部分按 HyperOS OS4.0.8.0.XPBCNXM 的 SystemUI 实现适配，不依赖应用包名或推送来源。仅处理同一条通知从正常或高重要性渠道切换到低重要性、无声无振动渠道，并带有 `ONLY_ALERT_ONCE` 的更新。首次静音通知、应用明确标记静音的通知和用户手动调整过重要性、声音或振动的目标渠道不参与。

- 状态栏沿用原有的图标数量、去重和勿扰规则。
- 亮屏锁屏时保留原先允许显示的通知。若新渠道因默认名单被隐藏，只有原渠道明确允许锁屏显示、且用户未明确禁止时才沿用原权限。分组摘要和子通知分别判断。
- 进入息屏、Doze 或息屏提醒时恢复原有锁屏过滤。模块不修改通知渠道、系统排序或提醒设置。

## 安装

1. 从 Actions 的最近一次 Build 运行中下载 APK 并安装。
2. 在 LSPosed 中启用模块，作用域勾选「系统框架」和「系统界面」。只勾选系统框架时启用 FCM 解冻、广播、划卡清理和冷启动优化。
3. 首次启用或从旧版新增系统界面作用域后重启手机。之后更新模块会自动热重载。

## 验证

```sh
adb logcat -s HyperOSFCM
```

系统框架部分正常时会看到 `Installed 11/11 hooks`。熄屏 30 秒后执行下面的命令，不应再出现 `gmsUids size` 的日志：

```sh
adb logcat -d | grep triggerGMSLimitAction
```

系统框架中的各项 hook 独立安装。划卡保护依赖划卡入口和单进程清理两处 hook，冷启动许可依赖广播来源和自启动检查两处 hook。系统界面的显示修复需要配套方法全部可用，安装失败时保留系统原有显示行为。

## 构建

只通过 GitHub Actions 构建，见 `.github/workflows/build.yml`。推送到 `master` 或手动触发时，会运行单元测试、构建并签名 release 包，APK 作为 workflow artifact 上传，保留 14 天。不构建 debug 包，也不创建 GitHub Release。

仓库需要配置以下 Secrets：

| Secret | 内容 |
|--------|------|
| `ANDROID_KEYSTORE_BASE64` | 密钥库文件的 Base64 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_ALIAS` | 密钥别名 |
| `ANDROID_KEY_PASSWORD` | 密钥密码 |

每次构建必须使用同一个密钥，否则无法覆盖安装，也无法热重载。
