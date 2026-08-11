# Canvas Folia Guard Remover (CanvasHotPatch fixed)

> ⚠️ **聲明：這不是一個安全的做法，只是臨時性解決方案。**
> 本專案使用 JVM agent 在類別載入時直接移除 Minecraft 伺服器核心的執行緒安全檢查（thread guard）。
> 這會**關閉** Canvas 26.2 內建的 Folia 非同步操作防護，可能導致資料競爭、不穩定或意外行為。
> **請勿視為正式修復**——正式做法是讓插件作者針對 Folia 進行正確修改。使用本專案所產生的任何後果由使用者自行承擔。

## 這是什麼

Canvas 26.2（Folia 分支核心）內建的 `TickGuard.guard()` / `TickThread.ensureTickThread()` 會對 GUI 相關操作做執行緒檢查，丟出：

```
IllegalStateException: Thread failed main thread check: Cannot close container async
IllegalStateException: Cannot init menu async
```

但部分插件（如 zMenu、Residence 的傳送/關閉容器流程）並未針對 Folia 撰寫，在 Canvas 上使用這些功能就會觸發崩潰。本 javaagent 在類別載入時，用 ASM 移除以下 3 個 guard 呼叫，作為**臨時繞過手段**：

- `Cannot init menu async`
- `Cannot close container async`
- `Cannot trigger criterion async`

作用範圍：`net/minecraft/server/level/ServerPlayer`、`net/minecraft/advancements/triggers/SimpleCriterionTrigger`。

## 本 repo 修了什麼

原版 `CanvasHotPatch.jar` 有一個會讓伺服器**啟動即崩潰**的 bug：

```
java.lang.VerifyError: Bad type on operand stack
  Location: net/minecraft/server/level/ServerPlayer.<init>(...)V @430: invokedynamic
```

根因：ASM visitor 緩衝尾隨 `ALOAD` 指令時，**沒有 override `visitInvokeDynamicInsn`**，導致 `aload_1; invokedynamic` 的 `aload_1` 被延遲輸出到 `invokedynamic` 之後，堆疊錯亂，產生無法通過 JVM 驗證的位元組碼。

修復：為 `StripGuardCalls` 補上 6 個會影響堆疊的 visitor override（`visitInvokeDynamicInsn`、`visitIntInsn`、`visitTableSwitchInsn`、`visitLookupSwitchInsn`、`visitIincInsn`、`visitMultiANewArrayInsn`），一律先 `flushBuffer()` 再轉交。Guard-stripping 行為與 log 格式原封不動。

## 內容

| 檔案 | 說明 |
|---|---|
| `CanvasHotPatch-fixed.jar` | 修復後的 agent（可直接使用） |
| `src/CanvasHotPatchAgent.java` | 完整原始碼（可自行編譯） |

## Build

需要 Java 25+ 的 `javac`（原 jar 是 major version 69）：

```bash
javac --release 25 -cp CanvasHotPatch.jar -d build/out src/CanvasHotPatchAgent.java
cp CanvasHotPatch.jar CanvasHotPatch-fixed.jar
cd build/out && jar uf ../../CanvasHotPatch-fixed.jar CanvasHotPatchAgent*.class
```

## 使用方式

在伺服器啟動參數加上 javaagent：

```
-javaagent:canvas-agent/CanvasHotPatch.jar
```

適用於 Canvas 26.2。其他核心版本未驗證。

## 驗證

啟動 log（stdout）應看到：

```
[CanvasHotPatch] agent active - stripping 3 Canvas GUI thread-guards
[CanvasHotPatch]   removed io/canvasmc/canvas/util/TickGuard.guard("Cannot init menu async")
[CanvasHotPatch]   removed io/canvasmc/canvas/util/TickGuard.guard("Cannot close container async")
[CanvasHotPatch] transformed net/minecraft/server/level/ServerPlayer
[CanvasHotPatch]   removed ca/spottedleaf/moonrise/common/util/TickThread.ensureTickThread("Cannot trigger criterion async")
[CanvasHotPatch] transformed net/minecraft/advancements/triggers/SimpleCriterionTrigger
```

無 `VerifyError` 且伺服器正常進入 `Done` 即為成功。

## 授權

原 agent 出處不明，本 repo 為反組譯重建 + bug 修復，僅供內部使用。
