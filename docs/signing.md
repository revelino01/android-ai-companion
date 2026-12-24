# Release signing

CI signs the release APKs with one release key that lives only in this repository's
GitHub Actions secrets. Every release uses the same key, so a new release installs over
the last one and scanners see the same app each time. The key is never committed.

Until the four secrets below are set, CI still builds and tests everything, skips the
signed release step with a notice, and releases the debug APKs instead.

## 1. Make the key (once, on your PC)

You need `keytool`, which comes with any Java JDK and with Android Studio
(`C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe`). In PowerShell:

```powershell
keytool -genkeypair -v -keystore ai-companion-release.jks -storetype PKCS12 -alias ai-companion -keyalg RSA -keysize 4096 -validity 10000
```

It asks for a password (twice) and a few name fields. A name and country are enough;
the rest can stay blank. With a PKCS12 keystore the key password is the same as the
store password.

## 2. Turn the keystore into text

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("ai-companion-release.jks")) | Set-Clipboard
```

That copies the keystore, as one line of base64, to the clipboard.

## 3. Add the secrets

On GitHub, open the repository's **Settings > Secrets and variables > Actions** and add
four repository secrets with **New repository secret**:

| Secret | Value |
|--------|-------|
| `ANDROID_KEYSTORE_BASE64` | the base64 text from step 2 (paste) |
| `ANDROID_KEYSTORE_PASSWORD` | the password you chose in step 1 |
| `ANDROID_KEY_ALIAS` | `ai-companion` |
| `ANDROID_KEY_PASSWORD` | the same password again |

The names must match exactly. Nobody can read a secret back after saving it, not even
the repository owner, so keep your own copy.

## 4. Keep the key safe

Back up `ai-companion-release.jks` and its password somewhere safe, such as a password
manager, and don't commit either. If the key is lost, the next release needs a new key,
and everyone has to uninstall before they can install it. Delete the clipboard copy and
any stray base64 text once the secret is saved.

## What CI does

`tools/ci_sign_release.sh` writes the keystore to the runner's temp folder, builds
`assembleStandardRelease` and `assembleParseRelease`, checks the signature with
`apksigner`, prints the certificate's SHA-256 in the run's notices, and deletes the
keystore. The same SHA-256 on every run means the same key. The signed APKs upload as
the `ai-companion-release-standard` and `ai-companion-release-parse` artifacts, and a
push to `main` releases them.

The first signed release has a different key from the debug builds released before it,
so Android asks you to uninstall the old app once. Copy anything you need out of the app
first.
