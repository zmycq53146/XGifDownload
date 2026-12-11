# X 动图 → GIF

把 X（推特）上的动图下载下来，转成**真正的 GIF** 文件，直接存进相册。

X 上的"GIF"实际是 H.264 的 MP4。直接用下载器保存得到的是视频，转发到微信或 Discord 里也不会动。这个 App 负责把它还原成 `.gif`。

## 安装

仓库不存放构建产物，APK 需要自己构建：

```bash
# 需要 JDK 17；Android SDK 通过 ANDROID_HOME 或 local.properties 的 sdk.dir 指定
package.bat
```

`package.bat`（或 `powershell -File package.ps1`）会先把 `versionName` 的 PATCH 位和 `versionCode` 各 +1，再跑完单元测试、独立解码器校验和签名验证，然后把 release 和 debug 两个包写到 `dist/`，文件名带新版本号，并同步下面这行里的版本。`dist/` 里只保留当前版本的两个包。

真正干活的是 `scripts/verify.ps1`，根目录这两个文件只是它的入口；直接跑 `scripts/verify.ps1` 也同样是打包，同样会递增版本。打包失败（构建、测试或签名任一项没过）会把版本号改动整个回滚，`dist/` 里已有的包也保持原样，不会占掉一个版本号。

用 adb 安装：

```bash
adb install -r dist/XGifDownloader-0.1.6-release.apk
```

`keystore.properties` 和 `keystore/` 不随仓库分发，没有它们时 release 包会用 debug 密钥签名，装到手机上一样能用，只是不能用于上架更新。

最低 Android 8.0（API 26），target API 35。

## 用法

1. 在 X App 里点「分享 → 复制链接」
2. 打开本 App，点「粘贴」→「开始解析」
3. 原片下载完直接播放（循环、静音），选推荐档位，或分别挑分辨率和帧率
4. 点「转换为 GIF」；生成后点「保存到相册」写入 `Pictures/XGif`
5. 想换档位时点「调整档位再转一次」回到设置页

也支持直接分享链接到本 App（选择 X 动图 → GIF 作为分享目标），或点击 x.com 链接时选择用它打开。

「最近转换」里的记录点一下会弹出预览层，可以直接播放、保存、分享或删除，不会打断当前正在处理的推文。

## 实现要点

纯 Kotlin + Compose，没有用 ffmpeg 之类的原生库。

### 取原始媒体

X 自己的 API 要登录才能读推文，所以走公开的镜像接口（FxTwitter，失败时回退 VxTwitter）拿到 `video.twimg.com` 上的 MP4 直链，然后直接下载。

`TweetUrlParser` 能吃下 X 上所有链接形态：`/status/<id>`、`/status/<id>/photo/1`、`/i/web/status/<id>`、带 `?s=46` 查询串的、twitter.com 的、镜像站的、不带 `http://` 的，以及夹在一段中文里的一整块分享文本。

下载缓存按「推文 + 媒体 URL」区分（`x_<id>_<url hash>.mp4`）。早先只按推文 ID 命名，一条推文里有多个动图时切到第二张会命中第一张的缓存文件，预览和原片尺寸都会跟着错。

### GIF 编码

`gif/` 下是自己写的编码器，不依赖任何第三方库：

- **`ColorQuantizer`** — 中位切分量化。整个动画共用一份调色板，避免逐帧换色导致闪烁。查表用 15-bit 缓存（32768 项）加速。
- **`GifEncoder`** — 输出 GIF89a，含 NETSCAPE 无限循环扩展、逐帧 Graphic Control Extension。
- **增量帧** — 与上一帧比较，只编码变化区域的最小包围盒。静态背景场景实测省 81%。
- **`LzwEncoder`** — GIF 变体的 LZW，按子块（≤255 字节）输出。码宽增长时机按解码器行为对齐。

### 预览

下载完直接把原片交给 ExoPlayer 播放（循环、静音、TextureView 输出），不再做任何抽帧。

这样做有两个好处：

- 下载完立刻能看，省掉了原来介于「下载」和「预览」之间的一次性抽帧等待。
- ExoPlayer 自带 MP4 extractor，不依赖平台的 `MediaExtractor` / `MediaMetadataRetriever`，因此不受部分设备读不了带 `ctts` 容器的限制（见后面那一节）。平台解析器失败也不再意味着「无法预览」。

改动输出档位只影响编码，不动正在播放的预览。

### 抽帧

只在点「转换为 GIF」之后发生，三级回退，因为不同设备的媒体栈差异很大：

1. **`ManualMp4FrameSource`** — 自己解析 MP4（`Mp4SampleReader` 读 `avcC`、`stsz`、`stco`、`stsc`、`stts`、`ctts`、`stss`），把样本转成 Annex-B 直接喂 MediaCodec。绕开平台 `MediaExtractor` 的兼容问题。
2. **`CodecFrameSource`** — 平台 extractor + MediaCodec，按时间轴顺序解码，能取到精确帧。
3. **`RetrieverFrameSource`** — `MediaMetadataRetriever` 兜底。

按需优先顺序尝试，只有真正产出一帧才算可用。

### 保存

Android 10+ 走 `MediaStore`（`IS_PENDING` 事务写入），旧版本走 `MediaScannerConnection`。生成的文件先留在应用私有目录供历史列表使用，只有用户点「保存到相册」时才写进图库。

### 输出档位

分辨率（240p / 360p / 480p / 720p）和帧率（8 / 10 / 12 / 15 / 20 fps）分开选择，颜色数随输出宽度自动决定（128 / 192 / 256）。四个「推荐档位」只是把两者组合成常用搭配：手动改任一档后界面显示「自定义」。

**档位会按原片钳制**。编码器从不放大，所以比原片更宽的档位只会产出和窄档位完全相同的像素。下载完原片后会解析它的真实尺寸和帧率（`Mp4Parser`），只列出它填得满的档位：

| 原片 | 分辨率可选 | 说明 |
| --- | --- | --- |
| 358px / 15fps | 240p、原片 358px | 480p、720p 不出现；20fps 不出现 |
| 500px / 30fps | 240p、360p、480p、原片 500px | 「原片」保留真实 500px，不四舍五入到 480 |
| 1080px / 30fps | 240p、360p、480p、720p、原片 1080px | 全部档位都在 |

「原片」档跟随实际像素（副标题写的就是真实宽度），不再写死 720p。推荐档位里解析后完全相同的组合会被去掉，避免两个按钮产出同一个文件。容器读不出帧率时不做帧率钳制；解析失败时放行全部档位，退回以前的行为。

调色板也跟着**实际输出宽度**收敛：358px 的成片即便从 720p 档进来也只花 192 色，不会白付编码时间和体积。

档位只作用于编码，预览始终播放原片，所以切换档位不会触发任何重新解码。设置页底部会显示原片尺寸与帧率（如 `原片 358 × 372 · 15fps`），说明为什么高档位不见了。


## 测试

```bash
# 一条命令跑完所有检查（单元测试 + 设备测试 + 独立解码器校验 + 签名）
# 它同时是打包脚本：会递增版本号并把 APK 写进 dist/
powershell -File scripts/verify.ps1

# 或分开跑
./gradlew testDebugUnitTest            # 69 个 JVM 单元测试
./gradlew connectedDebugAndroidTest    # 15 个设备端测试（含端到端转换）
python scripts/verify_gif.py app/build/gif-fixtures
```

测试覆盖：

| 测试类 | 内容 |
| --- | --- |
| `TweetUrlParserTest` | 9 种链接形态、混合文本、非法输入 |
| `Mp4SampleReaderTest` | 解析 X 实际下发的 MP4（含平台解析器读不了的那种） |
| `AnnexBSampleTest` | 送入解码器的字节逐位校验（起始码、NAL 类型、参数集） |
| `Mp4RemuxerTest` | 重封装后样本逐字节不变、`ctts` 已移除、时长保留 |
| `GifEncoderTest` | 头部、调色板、增量帧、量化上限 |
| `GifStructureTest` | 逐块走查 GIF 结构合法性与帧数、延时 |
| `RealFootageEncodingTest` | 用真实推文画面帧跑完整编码流水线 |
| `QualityTiersTest` | 档位按原片宽/高/帧率钳制、推荐档位去重、调色板上限、帧数随帧率变化 |
| `GifFixtureWriterTest` | 产出 fixture 供外部解码器验证 |
| `GifPipelineDeviceTest` | 设备端：平台能解码/播放 GIF、存相册、历史、分享 |
| `FrameSamplingDeviceTest` | 设备端：解码器记忆、抽帧顺序与取消、单独跑转换 |
| `EndToEndConversionTest` | 设备端：X 的 MP4 → 重封装 → 解码 → GIF，并验证可播放 |

`RealFootageEncodingTest` 用的是问题报告里那条推文的画面（缩放到 200×206 存成 PPM）。实测：

- 真实推文 16 帧 → 366 KB GIF，Pillow 全部正确解码
- 量化平均误差 4.44/255
- 静态背景增量编码省 81.5%
- 设备端确认 `AnimatedImageDrawable` 能播放、相册副本字节一致

## 兼容性：`ctts` 容器问题与自动重封装

这是本项目踩到的最深的一个坑，值得单独说明。

**现象**：某些 Android 实现（实测 MuMu 模拟器）完全无法解析 X 下发的 MP4——`MediaExtractor` 报 `tracks=0`，`MediaMetadataRetriever` 连 `hasVideo` 都返回 `null`，而同一台设备解析自己录的 MP4 一切正常。

**根因**：X 的片段带 `ctts` box（composition time to sample）。用重封装实验逐个剥离容器特性后定位到它：

| 变体 | 结果 |
| --- | --- |
| 原样（含 ctts） | `hasVideo=null`，0 帧 |
| 去掉 `edts`（仍有 ctts） | `hasVideo=null`，0 帧 |
| **去掉 `ctts`** | **`hasVideo=yes`，5/5 帧** |
| 去掉 `edts` + `ctts` | 5/5 帧 |
| 完全重封装 | 5/5 帧 |

**处理**：`Mp4Remuxer` 在解码失败时自动重写容器——保留 `avc1`/`avcC` 和每个样本的原始字节，改写样本表为单 chunk 均匀时序，去掉 `ctts` 与 `edts`，然后重试整条解码链。

这台模拟器上现在可以完整跑通：预览 → 转换 → GIF → 存相册（实测产出 346×358、8 帧、417 KB 的 GIF 并写入 `Pictures/XGif`）。

代价是丢掉 B 帧重排序信息，播放变成解码顺序。X 的动图基本没有 B 帧，而且 GIF 本身就是固定帧序列，所以对本产品的输出没有影响。

排查过程中顺带修掉的实现缺陷：

| 缺陷 | 症状 | 修法 |
| --- | --- | --- |
| `csd-0`/`csd-1` 带了 Annex-B 起始码 | 解码器忽略参数集 | 改传裸 NAL |
| `ImageReader` 配成 RGBA_8888 | `Producer output buffer format: 0x4`，读不回帧 | 不配 Surface，走 YUV 输出 |
| `tkhd` 的 width/height 写成 0 | 解码器认为轨道尺寸为 0，拒绝出帧 | 从 `avc1` 读出真实尺寸 |
| `tkhd` flags 写成 0 | 轨道可能被视为禁用 | 置 `0x3`（enabled + in movie） |
| 只用 `createDecoderByType` 的默认解码器 | 设备上注册了多个 AVC 解码器 | 遍历所有注册解码器逐个试 |
| 以为 `configure()` 成功就等于能用 | 配置成功但零输出，误判为"格式不支持" | 必须真实产出一帧才算可用 |

重封装后 `stts` 使用单一均匀时长条目（而非两段以消掉取整余数），因为多条目表会让部分解析器失败；代价是总时长有轻微偏差（6.67s → 6.00s），而 GIF 输出按自己的采样率取帧，不受影响。

## 性能

转换 6.7 秒、346×358 的动图、输出 10fps（66 帧）在参考模拟器上实测：

| 阶段 | 耗时 |
| --- | --- |
| 下载 | 取决于网络 |
| 抽帧（66 帧，240p） | ~0.7 s |
| 调色板 + 编码 | ~1.0 s |
| 总计 | ~1.7 s |

抽帧只发生在点「转换为 GIF」之后。下载完的那一瞬间预览就已经在播了，所以「下载 → 看效果」之间没有额外等待。

编码阶段原本要 32 秒，原因是 `palette()` 在逐像素循环里被反复调用，每次都复制整个调色板数组。把它提到循环外后降到约 1 秒，输出字节完全不变。

抽帧以前约 6 秒。设备上的 `MediaCodec` 直接出空画面，于是退回 `MediaMetadataRetriever.getFrameAtTime`，每一帧都新开一个解码器。现在把 `avcC` 作为 `csd-0` 喂给解码器，按时间顺序解一次，并只把要留下的帧从 YUV 转成目标分辨率。同一条样片从 6.1 秒降到 0.7 秒。更低的帧率仍然更快，因为中间帧不再做色彩转换。

抽帧有 45 秒预算上限：超时且已取到至少 3 帧就用已有帧继续，连 3 帧都取不到则明确报错，不会无限转圈。

预览播放的是原片本身，与编码无关，因此改动档位不触发任何重新解码或重复下载。

## 已知限制

- **重封装会丢 B 帧重排序**。见上节，对本产品输出无影响。
- **超长视频未做内存优化**：抽帧时会同时在内存里保留所有采样帧（上限 400 帧）。一分钟以上的视频在低端机上可能吃紧。
- **仅支持 x.com / twitter.com 及少量公开镜像的推文链接**。不处理私密账号、需要登录的内容。
- **模拟器上的 `connectedDebugAndroidTest` 可能卡死**（仅影响开发验证，不影响 APK 使用）：MuMu 会向 adb 注册一个 `emulator-5554` 端点，Gradle 去连它的 console 端口失败后就挂住。绕过办法是跑测试前 `adb disconnect emulator-5554`，或者干脆在真机上验证。

## 真机验证清单

装好 `dist/XGifDownloader-0.1.6-release.apk` 后：

1. 在 X App 里找一条动图，点「分享 → 复制链接」
2. 打开本 App → 点「粘贴」→「开始解析」
3. 几秒内应出现**循环播放的原片**，并显示尺寸（如 `360 × 372`）
4. 分辨率只会列出原片填得满的档位，最后一项是「原片」并写着真实宽度；原片帧率低时高帧率档位也不出现
5. 选推荐档位，或分开选分辨率和帧率 → 点「转换为 GIF」→ 进度条走完
6. 结果页应显示 `尺寸 / 体积 / 帧数 / 时长`，且预览能播放；此时还**没有**写进相册
7. 点「保存到相册」后打开系统相册，在 `Pictures/XGif` 里应能看到这个 GIF
8. 点「分享」应能把它发到微信 / Discord 等
9. 点「最近转换」里的一条记录，应弹出预览层而不是切走页面；关闭后原来的结果和设置仍在

如果第 3 步原片放不出来，界面会提示「这台设备无法播放这段原片」，但转换按钮仍然可用——预览播放器和 GIF 编码器是两条独立路径，前者不行不代表后者不行。此时点底部的**「解码自检」**，弹出的报告里能看到每个解码器的单独结论。

## 结构

```
app/src/main/java/com/xgif/downloader/
├── core/
│   ├── TweetUrlParser.kt      链接解析
│   ├── PostApi.kt             FxTwitter / VxTwitter 客户端
│   ├── Http.kt                下载与重试
│   ├── Models.kt              档位枚举 + 按原片解析出的可选档位
│   ├── Mp4Parser.kt           尺寸/时长/帧率
│   ├── Mp4SampleReader.kt     样本表解析（自己实现）
│   ├── Mp4Remuxer.kt          容器规范化（去 ctts/edts）
│   ├── ManualMp4FrameSource.kt  自解析 + MediaCodec
│   ├── CodecFrameSource.kt    平台 extractor + MediaCodec
│   ├── GifConverter.kt        抽帧 → 量化 → 编码
│   └── DecodeProbe.kt         解码能力诊断
├── gif/
│   ├── ColorQuantizer.kt      中位切分量化
│   └── GifEncoder.kt          GIF89a + LZW
├── data/
│   ├── GallerySaver.kt        MediaStore 保存
│   └── HistoryStore.kt        转换记录
└── ui/                        Compose 界面
    └── components/
        └── ClipPlayer.kt      ExoPlayer 播放原片（预览）
```

## 版权

仅供个人收藏与分享。请尊重原作者。
