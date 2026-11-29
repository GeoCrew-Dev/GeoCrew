# 安卓发布与签名密钥

安卓客户端的正式版由 GitHub Actions 的 `Android release` 工作流（`.github/workflows/android-release.yml`）编译、签名、发布。发布的文件和命名按 [protocol/docs/releases.md](../protocol/docs/releases.md)，应用内的检查更新只认这样发布的版本。

## 发布一个版本

1. 确认 `main` 上的 CI 都通过。
2. 打标签并推上去：正式版 `android-v0.1.0`，预发布 `android-v0.1.0-rc.1`（预发布的后缀里要有数字，用来算 `versionCode`；次版本号和修订号不超过 99）。

   ```
   git tag android-v0.1.0 && git push origin android-v0.1.0
   ```

3. 工作流用标签里的版本号编出 `geocrew-android-<版本>.apk`，核对签名和版本号，生成 `SHA256SUMS`，用 `android/` 下的提交写更新说明，发到 GitHub Releases。带后缀的标记成预发布，应用不会提示。

版本号在编译时用 `-Pgeocrew.version` 传入；不传或不是正式的版本号（如默认的 `0.1.0-dev`）就是开发构建，`versionCode` 为 1。

## 签名密钥

签名密钥决定谁能给已经装好的同勘发更新：安卓只让同一把密钥签的新版本覆盖旧版本。**密钥丢了，就再也发不了能直接覆盖安装的更新**，所有用户只能卸载重装；在线工程（放在应用自己的目录里）会随卸载一起没了，`/sdcard/GeoCrew` 里的工程不受影响。密钥泄露了，别人就能发冒充同勘的更新。所以生成和保管都由负责人亲自做，不交给 AI，也不放进仓库。

### 生成（只做一次）

在自己的电脑上用 JDK 自带的 `keytool`：

```
keytool -genkeypair -keystore geocrew-release.jks -storetype PKCS12 -alias geocrew -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=GeoCrew"
```

按提示设密码（PKCS12 的密钥库密码和密钥密码相同）。`-validity 10000` 约 27 年，安卓要求证书在应用的整个生命期内有效。

### 备份

- 密钥库文件 `geocrew-release.jks` 至少存两份离线备份，放在不同的地方，比如一个加密的 U 盘和另一台电脑或保险柜里的另一份；不要只放在一台电脑上。
- 密码存进密码管理器，和文件分开放：只拿到文件没有密码用不了，反过来也一样。
- 每年检查一次备份还能打开：`keytool -list -keystore geocrew-release.jks`。
- 记下证书的 SHA-256 指纹（`keytool -list -v -keystore geocrew-release.jks` 里的 `SHA256`），写进本文末尾，发布后可以用 `apksigner verify --print-certs` 核对发布包是不是这把密钥签的。

### 交给发布工作流

在仓库的 Settings → Secrets and variables → Actions 里加四个 secret，或者用 `gh`（下面是 Git Bash、Linux 的写法；macOS 上第一行用 `base64 -i geocrew-release.jks`）：

```
base64 -w0 geocrew-release.jks | gh secret set ANDROID_KEYSTORE_BASE64 -R GeoCrew-Dev/GeoCrew
gh secret set ANDROID_KEYSTORE_PASSWORD -R GeoCrew-Dev/GeoCrew
gh secret set ANDROID_KEY_ALIAS -R GeoCrew-Dev/GeoCrew --body geocrew
gh secret set ANDROID_KEY_PASSWORD -R GeoCrew-Dev/GeoCrew
```

没设这几个 secret 时工作流直接失败，不会发出未签名的包。工作流把密钥解码到运行器的临时目录，用完删掉；secret 的值在日志里会被 GitHub 遮住。

### 以后换密钥

密钥泄露或要升级算法时，用安卓的签名轮换（APK 签名方案 v3，`apksigner rotate`）：新版本同时带上旧密钥对新密钥的授权，已装的应用照样能更新。应用内的检查更新按签名轮换历史比对证书（releases.md 第 4 节）。

## 证书指纹

（负责人生成密钥后填写。）
