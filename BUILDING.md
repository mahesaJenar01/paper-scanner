# Building Paper Scanner on Windows

Paper Scanner uses the application ID `com.mahesajenar.paperscanner`, the APK slug `paper-scanner`, and Gradle's Groovy DSL. Install JDK 17, Android SDK Platform 36, and Android SDK Build-Tools 36.0.0. For installation, install Android SDK Platform-Tools and connect a device with USB debugging enabled or start an emulator. Set `JAVA_HOME` and `ANDROID_HOME`, or set the SDK path in Android Studio's `local.properties`.

| Command | Result |
| --- | --- |
| `run.bat` or `run.bat install` | Build and install the debug APK |
| `run.bat build` | Build the debug APK in `app\build\outputs\apk\debug` |
| `run.bat clean` | Clean Gradle build outputs |
| `run.bat release` | Build, verify, and stage a signed release in `dist` |
| `gradlew.bat :app:lintDebug` | Run Android lint |

## Set up signing once

Create or select the production signing key yourself. For a new key, use Android Studio's **Generate Signed Bundle / APK** dialog and keep the key and its backups in a safe location. Copy `keystore.properties.example` to `keystore.properties` in the project root and fill in the keystore path, passwords, and key alias. Use forward slashes in Windows paths and Java properties escaping for any literal backslashes in passwords.

Keep the private key and credentials out of Git. Use the same signing key and application ID for the lifetime of the app. A release signed with a different key, including a debug build, cannot update an existing production installation.

## Create and publish a release

Edit `versionName` in `version.properties` when you want a new semantic release name. Keep the property format as `versionName=1.0.0` and let the release command manage `versionCode`.

```bat
copy keystore.properties.example keystore.properties
notepad keystore.properties
run.bat release
```

The script adds one to the current build code for Gradle, and verifies the built APK's signature, application ID and version. It publishes the APK locally as `dist\paper-scanner-<versionName>-<versionCode>.apk` without overwriting an existing file. It commits the incremented version only after staging the verified APK and applying retention. A failed build, signature check, copy or retention operation leaves the previous version and restores any APKs already removed by that attempt. Retention keeps the three newest Paper Scanner APKs by numeric build code. Other files in `dist` are left alone.

Push the project to a GitHub repository, then publish the new APK as a release asset from that checkout. The script prints the command using the actual output values. With the initial `versionCode=1` and `versionName=1.0.0`, the first successful release uses:

```bat
gh release create v1.0.0 "dist\paper-scanner-1.0.0-2.apk" --title "v1.0.0" --notes "Paper Scanner 1.0.0 (build 2)"
```

If that tag already exists, choose a new `versionName` and build again. Use a unique tag for each GitHub release. Commit and push the updated `version.properties` so future builds continue from the latest release code. In Obtainium, add the repository URL and install updates over the existing app. Uninstalling can delete local app data.
