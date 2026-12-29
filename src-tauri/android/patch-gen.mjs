// ⚠️ Android territory. Run after `tauri android init` (CI and local builds): the
// generated Gradle project under `src-tauri/gen/android` is not in git, so whatever the
// Android app needs beyond Tauri's template is added here. Every step is idempotent.
//
// - every `*.kt` in this folder into the app's package (our MainActivity replaces the
//   template's; PsysonicMedia + PsysonicMediaService: lock screen and background play;
//   PsysonicAutoService: Android Auto; PsysonicDownloadService: whole-library downloads
//   in the background; PsysonicWidgets: home screen widgets and Quick Settings tiles), and
//   everything under `res/` into the app's res/;
// - the manifest entries those need (services, Android Auto, permissions);
// - Gradle dependencies: `androidx.media` (MediaSession, media notification), Media3's
//   ExoPlayer (PsysonicCarPlayer: Android Auto with the app closed) and the
//   Kotlin half of `rustls-platform-verifier` (reqwest checks certificates through
//   Android's trust store). The verifier ships it as a local Maven repository; its path
//   comes from `cargo metadata`, so the version always matches Cargo.lock;
// - the beta build (`PSYSONIC_ANDROID_BETA=1`): own application id and name, so the tester
//   APK installs next to the Play version.

import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const srcTauri = resolve(here, '..');
const appDir = join(srcTauri, 'gen', 'android', 'app');
const gradleFile = join(appDir, 'build.gradle.kts');
const manifestFile = join(appDir, 'src', 'main', 'AndroidManifest.xml');
const packageDir = join(appDir, 'src', 'main', 'java', 'dev', 'psysonic', 'player');

const ANDROIDX_MEDIA = 'androidx.media:media:1.7.0';
/** `CarConnection`: whether the phone is in a car right now. */
const CAR_APP = 'androidx.car.app:app:1.7.0';
const MEDIA3_EXOPLAYER = 'androidx.media3:media3-exoplayer:1.11.1';
// Android TV build only (see TV_BUILD). The template's Kotlin (1.9.25) is too old for current
// Compose; the TV build raises it to the last line that still takes the Tauri plugins'
// `kotlinOptions` blocks (2.2 makes them an error). The phone build keeps the template's.
// Compose stays at 1.11 (BOM 2026.06): 1.12 needs Android Gradle plugin 9.1 and compileSdk 37.
const TEMPLATE_KOTLIN = '1.9.25';
const TV_KOTLIN = '2.1.21';
const TV_COMPOSE_BOM = 'androidx.compose:compose-bom:2026.06.01';
const TV_MATERIAL = 'androidx.tv:tv-material:1.1.0';
const TV_ACTIVITY_COMPOSE = 'androidx.activity:activity-compose:1.13.0';
const TV_COROUTINES = 'org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2';
// The QR code on the TV (the hub guide's address): only the encoder is used.
const TV_ZXING = 'com.google.zxing:core:3.5.4';

/** Google's copy of Maven Central (see the Maven Central step). */
const MAVEN_CENTRAL_MIRROR = 'https://maven-central.storage-download.googleapis.com/maven2/';

/** Ends every line this script adds to build.gradle.kts (see the Gradle step). */
const GRADLE_TAG = '// psysonic-gen';
/** Markers of an older version of this script, which added each block only once. */
const LEGACY_MARKER = /<!-- psysonic: |\/\/ psysonic: /;
const REGENERATE = 'delete src-tauri/gen/android, then run `npx tauri android init --ci`, this script and '
  + '`npx tauri icon src-tauri/icons/ios-app-icon.png`';

// A generated project lives on between local builds: what this script put there and later
// dropped must go again, or a removed Kotlin file or resource stays in the next APK.

// ── Kotlin sources. The template's only file in the package is the MainActivity this
// folder replaces (its own code sits in `generated/`), so any other top-level `.kt` is ours.
const kotlinSources = readdirSync(here).filter(f => f.endsWith('.kt'));
for (const file of kotlinSources) {
  copyFileSync(join(here, file), join(packageDir, file));
}
// Android TV build only (`PSYSONIC_ANDROID_TV=1`, with Cargo's `tv` feature): the native TV
// screens from ./tv and the hook that shows them. A phone build has none of it; what a TV
// build left in a long-lived generated project is removed by the loop below.
const TV_BUILD = process.env.PSYSONIC_ANDROID_TV === '1';
/** The TV launcher banner's drawable (`tv/res/drawable-xhdpi/<name>.png`). */
const TV_BANNER = 'tv_banner';
const tvSources = TV_BUILD ? readdirSync(join(here, 'tv')).filter(f => f.endsWith('.kt')) : [];
for (const file of tvSources) {
  copyFileSync(join(here, 'tv', file), join(packageDir, file));
  kotlinSources.push(file);
}
if (TV_BUILD) {
  const activityFile = join(packageDir, 'MainActivity.kt');
  const hookAt = /^( *)override fun onWebViewCreate\(webView: WebView\) \{\r?\n/m;
  const activity = readFileSync(activityFile, 'utf8');
  if (!hookAt.test(activity)) throw new Error('MainActivity.kt: no onWebViewCreate for the TV hook');
  const nl = activity.includes('\r\n') ? '\r\n' : '\n';
  // The phone's portrait lock (`allowLandscape`) must not reach a TV: it would turn the
  // picture on its side.
  const lockAt = /^(  )fun allowLandscape\(allowed: Boolean\) \{\r?\n/m;
  if (!lockAt.test(activity)) throw new Error('MainActivity.kt: no allowLandscape for the TV hook');
  writeFileSync(activityFile, activity
    .replace(hookAt, (match, indent) => `${match}${indent}  TvNative.attach(this, webView)${nl}`)
    .replace(lockAt, (match, indent) => `${match}${indent}  if (TvNative.isTv(this)) return${nl}`));
}
// The TV screens' own ART profile (`tv/baseline-prof.txt`, every Tv* class hot and startup):
// the libraries bring theirs, the app's Compose code ran interpreted or JIT until the device's
// background dexopt got to it. Only the TV build carries it.
const appProfile = join(appDir, 'src', 'main', 'baseline-prof.txt');
if (TV_BUILD) copyFileSync(join(here, 'tv', 'baseline-prof.txt'), appProfile);
else rmSync(appProfile, { force: true });
for (const entry of readdirSync(packageDir, { withFileTypes: true })) {
  if (entry.isFile() && entry.name.endsWith('.kt') && !kotlinSources.includes(entry.name)) {
    rmSync(join(packageDir, entry.name));
    console.log(`[patch-gen] removed ${entry.name} (no longer in src-tauri/android)`);
  }
}

// ── JVM unit tests (`./gradlew :app:testUniversalReleaseUnitTest`): every `*.kt` in ./test,
// and in a TV build ./tv/test. The template brings none of its own, so the folder is ours and
// mirrors those folders exactly.
const testTarget = join(appDir, 'src', 'test', 'java', 'dev', 'psysonic', 'player');
rmSync(testTarget, { recursive: true, force: true });
for (const testSource of [join(here, 'test'), ...(TV_BUILD ? [join(here, 'tv', 'test')] : [])]) {
  if (!existsSync(testSource)) continue;
  mkdirSync(testTarget, { recursive: true });
  for (const file of readdirSync(testSource).filter(f => f.endsWith('.kt'))) {
    copyFileSync(join(testSource, file), join(testTarget, file));
  }
}

// ── Resources: everything under ./res (drawables, xml) into the app's res/. The template has
// files of its own there, so what came from here is listed, and only that list is cleaned up.
// A TV build also takes ./tv/res (the launcher banner); a phone build leaves it out.
const resTarget = join(appDir, 'src', 'main', 'res');
const resRecord = join(appDir, 'psysonic-res.json');
const copiedRes = [];
for (const resSource of [join(here, 'res'), ...(TV_BUILD ? [join(here, 'tv', 'res')] : [])]) {
  for (const folder of readdirSync(resSource)) {
    mkdirSync(join(resTarget, folder), { recursive: true });
    for (const file of readdirSync(join(resSource, folder))) {
      copyFileSync(join(resSource, folder, file), join(resTarget, folder, file));
      copiedRes.push(`${folder}/${file}`);
    }
  }
}
const previousRes = existsSync(resRecord) ? JSON.parse(readFileSync(resRecord, 'utf8')) : [];
for (const stale of previousRes.filter(path => !copiedRes.includes(path))) {
  rmSync(join(resTarget, stale), { force: true });
  console.log(`[patch-gen] removed res/${stale} (no longer in src-tauri/android/res)`);
}
writeFileSync(resRecord, `${JSON.stringify(copiedRes, null, 2)}\n`);

// ── Manifest: each permission and the service only once
const PERMISSIONS = [
  'android.permission.FOREGROUND_SERVICE',
  'android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK',
  'android.permission.FOREGROUND_SERVICE_DATA_SYNC',
  'android.permission.WAKE_LOCK',
  'android.permission.ACCESS_NETWORK_STATE',
  'android.permission.POST_NOTIFICATIONS',
];
// The music alarm's permissions (PsysonicAlarm): exact alarms, set again after a reboot,
// shown over the lock screen, opened over a phone in use, exempt from battery saving. Play
// Protect blocks a sideloaded APK that asks for them as a harmful app; measured on a Honor
// 28.10., any set that keeps the alarm working was blocked, the build without all of them
// passed as safe. The alarm is off on Android until Psysonic ships through the Play Store
// (`ANDROID_ALARM_AVAILABLE`), and an older generated manifest loses them here.
const RETIRED_PERMISSIONS = [
  'android.permission.USE_EXACT_ALARM',
  'android.permission.SCHEDULE_EXACT_ALARM',
  'android.permission.RECEIVE_BOOT_COMPLETED',
  'android.permission.USE_FULL_SCREEN_INTENT',
  'android.permission.SYSTEM_ALERT_WINDOW',
  'android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS',
  // Only the alarm vibrates.
  'android.permission.VIBRATE',
];
// Everything this script adds to the manifest sits between `<!-- psysonic-gen begin: … -->`
// and `<!-- psysonic-gen end: … -->` and is written anew on every run: an entry that changed
// or went away here is gone from a long-lived generated project too.
// `[ \t]`, not `\s`: in a CRLF file `^` also matches after the `\r`.
const internet = /^([ \t]*<uses-permission android:name="android\.permission\.INTERNET" \/>\r?\n)/m;
const appClose = /^([ \t]*<\/application>)/m;
let manifest = readFileSync(manifestFile, 'utf8');
if (!internet.test(manifest) || !appClose.test(manifest)) {
  throw new Error('AndroidManifest.xml does not look like the Tauri template');
}
if (LEGACY_MARKER.test(manifest)) {
  throw new Error(`AndroidManifest.xml was patched by an older patch-gen; ${REGENERATE}`);
}
const eol = manifest.includes('\r\n') ? '\r\n' : '\n';
manifest = manifest.replace(/^[ \t]*<!-- psysonic-gen begin: ([\w-]+) -->\r?\n[\s\S]*?^[ \t]*<!-- psysonic-gen end: \1 -->\r?\n/gm, '');
const manifestBlock = (name, indent, body) =>
  [`${indent}<!-- psysonic-gen begin: ${name} -->`, ...body.split('\n'), `${indent}<!-- psysonic-gen end: ${name} -->`]
    .join(eol) + eol;
const addToApplication = (name, body) => {
  manifest = manifest.replace(appClose, match => `${manifestBlock(name, '        ', body)}${match}`);
};

const missing = PERMISSIONS.filter(p => !manifest.includes(`android:name="${p}"`));
if (missing.length > 0) {
  const lines = missing.map(p => `    <uses-permission android:name="${p}" />`).join('\n');
  manifest = manifest.replace(internet, match => `${match}${manifestBlock('permissions', '    ', lines)}`);
}
// Rewind saves its pages to the gallery (PsysonicFiles.saveImageToGallery). Android 10+
// needs no permission for the app's own pictures; Android 9 only writes shared storage with
// this one, so it is limited to that version.
manifest = manifest.replace(internet, match => `${match}${manifestBlock('legacy-storage', '    ',
  '    <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="28" />')}`);
// The hub's QR scan (tauri-plugin-barcode-scanner) declares the camera as a required feature,
// and Play then hides the app from every device without one: 1057023 lost 349 devices against
// 1057011, every Android Auto (car) device and most Chromebooks among them. The camera is only
// for that scan, so it is optional; the merged manifest is checked in the Gradle block below.
// Its CAMERA permission alone makes Play imply a required rear camera (`android.hardware.camera`,
// shown by `aapt2 dump badging` as uses-implied-feature), so that one is declared optional too.
if (!manifest.includes('xmlns:tools=')) {
  manifest = manifest.replace(
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android"',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools"',
  );
  if (!manifest.includes('xmlns:tools=')) throw new Error('AndroidManifest.xml: no <manifest> root to add xmlns:tools to');
}
// Touchscreen (TV build only): Play lists an app for TVs only when it does not require one (a
// TV has none). The phone build's manifest stays as it was.
manifest = manifest.replace(internet, match => `${match}${manifestBlock('optional-features', '    ',
  ['android.hardware.camera.any', 'android.hardware.camera', ...(TV_BUILD ? ['android.hardware.touchscreen'] : [])]
    .map(name => `    <uses-feature android:name="${name}" android:required="false" tools:replace="android:required" />`)
    .join('\n'))}`);
// Leanback: Play's dedicated Android TV track only takes bundles that require it, and a
// phone bundle must not (Play would then hide it from phones). The template declares it
// optional; the TV build flips it, a phone build after a TV build flips it back.
const leanbackAt = /(<uses-feature android:name="android\.software\.leanback" android:required=")(?:true|false)(")/;
if (!leanbackAt.test(manifest)) throw new Error('AndroidManifest.xml: no android.software.leanback feature');
manifest = manifest.replace(leanbackAt, `$1${TV_BUILD}$2`);
// The TV launcher's banner (320 × 180, `tv/res/drawable-xhdpi`): Play requires one for a TV
// app. Only the TV build carries it; a phone build after a TV build loses it again.
manifest = manifest.replace(/\s+android:banner="[^"]*"/, '');
if (TV_BUILD) {
  if (!/<application\b/.test(manifest)) throw new Error('AndroidManifest.xml: no <application> for the TV banner');
  manifest = manifest.replace(/<application\b/, `<application${eol}        android:banner="@drawable/${TV_BANNER}"`);
}
// No Android backup: the app's storage holds the server logins (web view storage) and
// stream addresses that carry them (car-snapshot.json). Settings > Backup exports what a
// user wants to keep. allowBackup covers Android up to 11, the rules file cloud backup and
// device transfer from Android 12.
const backupAttributes = [
  'android:allowBackup="false"',
  'android:fullBackupContent="false"',
  'android:dataExtractionRules="@xml/data_extraction_rules"',
];
for (const attribute of backupAttributes) {
  const name = attribute.split('=')[0];
  if (!manifest.includes(`${name}=`)) {
    manifest = manifest.replace(/<application(\r?\n)/, (match, lineEnd) => `${match}        ${attribute}${lineEnd}`);
  }
  if (!manifest.includes(attribute)) throw new Error(`AndroidManifest.xml: could not set ${attribute}`);
}
// The activity handles these changes itself: recreated, it took the web view and the music
// down with it (a changed font size or display size stopped playback). The web view picks a
// new font size up at the next start. TV build only, `navigation`: a Bluetooth remote or a
// gamepad coming or going (a TV's everyday case) recreated it as well; a phone build after a
// TV build drops it again.
const tvConfigChanges = ['navigation'];
const extraConfigChanges = ['density', 'fontScale', 'layoutDirection', ...(TV_BUILD ? tvConfigChanges : [])];
manifest = manifest.replace(/android:configChanges="([^"]*)"/, (match, list) => {
  const have = list.split('|').filter(change => TV_BUILD || !tvConfigChanges.includes(change));
  const add = extraConfigChanges.filter(change => !have.includes(change));
  return `android:configChanges="${[...have, ...add].join('|')}"`;
});
const configChanges = (manifest.match(/android:configChanges="([^"]*)"/)?.[1] ?? '').split('|');
for (const change of extraConfigChanges) {
  if (!configChanges.includes(change)) {
    throw new Error(`AndroidManifest.xml: could not add ${change} to configChanges`);
  }
}
addToApplication('google-cast', `        <meta-data
            android:name="com.google.android.gms.cast.framework.OPTIONS_PROVIDER_CLASS_NAME"
            android:value="dev.psysonic.player.PsysonicCastOptionsProvider" />`);
addToApplication('media-service', `        <service
            android:name=".PsysonicMediaService"
            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />`);
for (const p of RETIRED_PERMISSIONS) {
  const line = new RegExp(`^[ \t]*<uses-permission android:name="${p.replaceAll('.', '\\.')}"[^>]*/>\r?\n`, 'm');
  if (line.test(manifest)) {
    manifest = manifest.replace(line, '');
    console.log(`[patch-gen] manifest: removed ${p}`);
  }
}
// A library can bring a retired permission back into the merged manifest (VIBRATE stayed
// there after the line above went): the merger drops it with tools:node="remove".
manifest = manifest.replace(internet, match => `${match}${manifestBlock('retired-permissions', '    ',
  RETIRED_PERMISSIONS.map(p => `    <uses-permission android:name="${p}" tools:node="remove" />`).join('\n'))}`);
addToApplication('alarm', `        <receiver
            android:name=".PsysonicAlarmReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
                <action android:name="android.intent.action.TIME_SET" />
                <action android:name="android.intent.action.TIMEZONE_CHANGED" />
            </intent-filter>
        </receiver>
        <service
            android:name=".PsysonicAlarmService"
            android:exported="false"
            android:foregroundServiceType="mediaPlayback" />`);
addToApplication('download-service', `        <service
            android:name=".PsysonicDownloadService"
            android:exported="false"
            android:foregroundServiceType="dataSync" />`);
addToApplication('android-auto', `        <service
            android:name=".PsysonicAutoService"
            android:exported="true">
            <intent-filter>
                <action android:name="android.media.browse.MediaBrowserService" />
            </intent-filter>
        </service>
        <meta-data
            android:name="com.google.android.gms.car.application"
            android:resource="@xml/automotive_app_desc" />`);
// Home screen widgets and Quick Settings tiles (PsysonicWidgets, PsysonicWidgetProviders).
const provider = (name, label, info) => `        <receiver
            android:name=".${name}"
            android:exported="false"
            android:label="@string/${label}">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/${info}" />
        </receiver>`;
const tile = (name, label, icon) => `        <service
            android:name=".${name}"
            android:exported="true"
            android:icon="@drawable/${icon}"
            android:label="@string/${label}"
            android:permission="android.permission.BIND_QUICK_SETTINGS_TILE">
            <intent-filter>
                <action android:name="android.service.quicksettings.action.QS_TILE" />
            </intent-filter>
            <meta-data
                android:name="android.service.quicksettings.ACTIVE_TILE"
                android:value="true" />
        </service>`;
addToApplication('widgets', `${provider('PsysonicCoverWidget', 'widget_cover', 'psysonic_widget_cover')}
${provider('PsysonicNowWidget', 'widget_now', 'psysonic_widget_now')}
${provider('PsysonicMixWidget', 'widget_mix', 'psysonic_widget_mix')}
${provider('PsysonicRecentWidget', 'widget_recent', 'psysonic_widget_recent')}
        <activity
            android:name=".PsysonicWidgetActivity"
            android:exported="false"
            android:excludeFromRecents="true"
            android:noHistory="true"
            android:taskAffinity=""
            android:theme="@android:style/Theme.Translucent.NoTitleBar" />
${tile('PsysonicPlayTile', 'tile_play_pause', 'ic_tile_play_pause')}
${tile('PsysonicMixTile', 'widget_mix', 'ic_tile_shuffle')}`);
// Labels as placeholders, so the beta build (Gradle below) can rename itself.
for (const [resource, placeholder] of [
  ['@string/app_name', 'appLabel'],
  ['@string/main_activity_title', 'activityLabel'],
]) {
  const label = `android:label="${resource}"`;
  if (manifest.includes(label)) {
    manifest = manifest.replace(label, `android:label="\${${placeholder}}"`);
    console.log(`[patch-gen] manifest: ${resource} label as \${${placeholder}}`);
  } else if (!manifest.includes(`android:label="\${${placeholder}}"`)) {
    throw new Error(`AndroidManifest.xml has no ${resource} label`);
  }
}
writeFileSync(manifestFile, manifest);

// ── R8 (release builds) cannot see JNI calls into the verifier. The template already
// feeds every `*.pro` under app/ to R8.
writeFileSync(
  join(appDir, 'rustls-platform-verifier.pro'),
  '-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }\n',
);

// ── Gradle. Every line this script adds ends in `// psysonic-gen`; they are all taken out and
// written anew on every run, so a changed version or a dropped setting does not linger.
let gradle = readFileSync(gradleFile, 'utf8');
if (LEGACY_MARKER.test(gradle)) {
  throw new Error(`build.gradle.kts was patched by an older patch-gen; ${REGENERATE}`);
}
const gradleEol = gradle.includes('\r\n') ? '\r\n' : '\n';
gradle = gradle
  .split(/\r?\n/)
  .filter(line => !line.trimEnd().endsWith(GRADLE_TAG))
  .join(gradleEol);
/** `text` with every line tagged, each followed by the file's line end. */
const tagged = text => text.split('\n').map(line => `${line} ${GRADLE_TAG}${gradleEol}`).join('');

const depsOpen = /^dependencies \{\r?\n/m;
if (!depsOpen.test(gradle)) throw new Error('no top-level dependencies block in build.gradle.kts');
const namespaceLine = /^( *)namespace = "dev\.psysonic\.player"\r?\n/m;
if (!namespaceLine.test(gradle)) throw new Error('no namespace line in build.gradle.kts');
const applicationIdLine = /^( *)applicationId = "dev\.psysonic\.player"\r?\n/m;
if (!applicationIdLine.test(gradle)) throw new Error('no applicationId line in build.gradle.kts');

// Dependencies: `androidx.media` (MediaSession, media notification), Media3's ExoPlayer (the
// car player) and the Kotlin half of `rustls-platform-verifier`, which ships as a local Maven
// repository; its path comes from `cargo metadata`, so the version always matches Cargo.lock.
const metadata = JSON.parse(
  execFileSync(
    'cargo',
    ['metadata', '--format-version', '1', '--filter-platform', 'aarch64-linux-android',
      '--manifest-path', join(srcTauri, 'Cargo.toml')],
    { encoding: 'utf8', maxBuffer: 256 * 1024 * 1024 },
  ),
);
const verifier = metadata.packages.find(p => p.name === 'rustls-platform-verifier-android');
if (!verifier) throw new Error('rustls-platform-verifier-android not in the Android dependency graph');
const mavenDir = join(dirname(verifier.manifest_path), 'maven').replaceAll('\\', '/');
gradle = gradle.replace(depsOpen, match => `${tagged(`repositories {
    maven {
        url = uri("${mavenDir}")
    }
}
`)}${match}${tagged(`    implementation("rustls:rustls-platform-verifier:${verifier.version}")
    implementation("${ANDROIDX_MEDIA}")
    implementation("com.google.android.gms:play-services-cast-framework:22.0.0")
    implementation("${CAR_APP}")
    implementation("${MEDIA3_EXOPLAYER}")`)}`);

// The car player streams through Android's own HTTP stack, which refuses plain http in a
// release build; a server on the home network often has no certificate. The app's own
// player (Rust) never asked Android, so this only brings the car player level with it.
const cleartextOff = 'manifestPlaceholders["usesCleartextTraffic"] = "false"';
if (gradle.includes(cleartextOff)) {
  gradle = gradle.replace(cleartextOff, 'manifestPlaceholders["usesCleartextTraffic"] = "true"');
}

// Our own signing key for tester and store builds, in place of the debug key: Play Protect
// started to block every new APK signed with the debug key as a harmful app (Honor,
// 28.10.: even an unchanged APK 122 repacked as a new file). The key stays outside the
// repository; PSYSONIC_ANDROID_SIGNING names a properties file with storeFile,
// storePassword, keyAlias and keyPassword. Without it (CI) the build signs as before.
// Android lint (`android-lint.yml`): the findings that were there when lint came in stay in
// `lint-baseline.xml` next to this script; any new one fails the run.
gradle = gradle.replace(namespaceLine, (match, indent) => `${match}${tagged(`${indent}System.getenv("PSYSONIC_ANDROID_SIGNING")?.let { path ->
${indent}    val signing = Properties().apply { file(path).inputStream().use { load(it) } }
${indent}    signingConfigs {
${indent}        create("psysonic") {
${indent}            storeFile = file(signing.getProperty("storeFile"))
${indent}            storePassword = signing.getProperty("storePassword")
${indent}            keyAlias = signing.getProperty("keyAlias")
${indent}            keyPassword = signing.getProperty("keyPassword")
${indent}        }
${indent}    }
${indent}}
${indent}lint {
${indent}    baseline = file("../../../android/lint-baseline.xml")
${indent}}
${indent}System.getenv("NDK_HOME")?.let { file(it) }?.takeIf { it.isDirectory }?.let { ndk ->
${indent}    ndkPath = ndk.path
${indent}    // AGP strips nothing when ndkVersion (its default) and the NDK at ndkPath differ.
${indent}    Properties().apply { file("\${ndk.path}/source.properties").inputStream().use { load(it) } }
${indent}        .getProperty("Pkg.Revision")?.let { ndkVersion = it }
${indent}}`)}`);
for (const type of ['debug', 'release']) {
  const open = new RegExp(`^( *)getByName\\("${type}"\\) \\{\\r?\\n`, 'm');
  if (!open.test(gradle)) throw new Error(`no ${type} build type in build.gradle.kts`);
  // The CI test APK (PSYSONIC_ANDROID_CI=1) is a release build, so it is not debuggable and
  // measures like the store build; without our key it signs with the debug key.
  const symbols = type === 'release'
    ? [
      '',
      '$INDENT    ndk { debugSymbolLevel = "SYMBOL_TABLE" }',
      '$INDENT    if (System.getenv("PSYSONIC_ANDROID_CI") == "1" && signingConfigs.findByName("psysonic") == null) {',
      '$INDENT        signingConfig = signingConfigs.getByName("debug")',
      '$INDENT    }',
    ].join('\n')
    : '';
  gradle = gradle.replace(open, (match, indent) =>
    `${match}${tagged(`${indent}    signingConfigs.findByName("psysonic")?.let { signingConfig = it }${symbols.replaceAll('$INDENT', indent)}`)}`);
}

// Native symbols. Tauri's template keeps them through `packaging` inside the debug build
// type, but `packaging` is not per build type: the release APK carried the Rust library
// unstripped (about 20 MB of symbol tables). Release strips them again; the symbol table
// goes into the bundle as native debug symbols for Play's crash reports. Stripping uses the
// NDK named by NDK_HOME (set by CI and the build scripts), see `ndkPath` above.
const stripRelease = `androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.keepDebugSymbols.set(emptySet())
    }
}`;

// The tester APK installs next to the Play version: Play owns `dev.psysonic.player`, an
// APK with the same id but another signature can only replace it. PSYSONIC_ANDROID_BETA=1
// builds `dev.psysonic.player.beta` named "Psysonic Beta"; the Kotlin package stays, and
// every intent, the file provider and the data folder already follow the application id.
gradle = gradle.replace(applicationIdLine, (match, indent) => `${match}${tagged(`${indent}manifestPlaceholders["appLabel"] = "@string/app_name"
${indent}manifestPlaceholders["activityLabel"] = "@string/main_activity_title"
${indent}if (System.getenv("PSYSONIC_ANDROID_BETA") == "1") {
${indent}    applicationIdSuffix = ".beta"
${indent}    manifestPlaceholders["appLabel"] = "Psysonic Beta"
${indent}    manifestPlaceholders["activityLabel"] = "Psysonic Beta"
${indent}} else if (System.getenv("PSYSONIC_ANDROID_CI") == "1") {
${indent}    // The CI test APK: next to the Play and the tester builds, never in their place.
${indent}    applicationIdSuffix = ".ci"
${indent}    manifestPlaceholders["appLabel"] = "Psysonic CI"
${indent}    manifestPlaceholders["activityLabel"] = "Psysonic CI"
${indent}}`)}`);
// A library that declares a hardware feature as required takes the app away from every device
// without it on Play (the camera of the QR scan, see the manifest above). The merged manifest
// may only carry optional features; anything else stops the build.
gradle = gradle.trimEnd() + gradleEol + tagged(`${stripRelease}
afterEvaluate {
    tasks.matching { it.name.startsWith("process") && it.name.endsWith("MainManifest") }.configureEach {
        doLast {
            outputs.files.asFileTree.matching { include("**/AndroidManifest.xml") }.forEach { merged ->
                val text = merged.readText()
                Regex("<uses-feature[^>]*>").findAll(text)
                    .filterNot { it.value.contains("android:required=\\"false\\"") }${TV_BUILD ? `
                    .filterNot { it.value.contains("android.software.leanback") }` : ''}
                    .forEach { throw GradleException("\${merged}: \${it.value} is required, Play would hide the app from devices without it; make it optional in patch-gen.mjs") }
                // A permission alone implies a required feature unless the feature is declared.
                if (text.contains("android.permission.CAMERA") &&
                    !Regex("<uses-feature[^>]*android.hardware.camera\\"[^>]*android:required=\\"false\\"").containsMatchIn(text)) {
                    throw GradleException("\${merged}: CAMERA implies a required android.hardware.camera; declare it optional in patch-gen.mjs")
                }${TV_BUILD ? `
                // A TV launcher row shows the banner; without one Play refuses the TV build.
                if (!text.contains("android:banner=\\"@drawable/${TV_BANNER}\\"")) {
                    throw GradleException("\${merged}: the TV build has no android:banner; see patch-gen.mjs")
                }
                // Play's dedicated TV track refuses a bundle that does not require leanback.
                if (!Regex("<uses-feature[^>]*android.software.leanback\\"[^>]*android:required=\\"true\\"").containsMatchIn(text)) {
                    throw GradleException("\${merged}: the TV build must require android.software.leanback; see patch-gen.mjs")
                }` : ''}
            }
        }
    }
}`);
if (TV_BUILD) {
  const kotlinPlugin = /^( *)id\("org\.jetbrains\.kotlin\.android"\)\r?\n/m;
  if (!kotlinPlugin.test(gradle)) throw new Error('app/build.gradle.kts: no kotlin.android plugin for the TV build');
  gradle = gradle.replace(kotlinPlugin, (match, indent) => `${match}${tagged(`${indent}id("org.jetbrains.kotlin.plugin.compose")`)}`);
  gradle = gradle.trimEnd() + gradleEol + tagged(`android {
    buildFeatures {
        compose = true
    }
}
dependencies {
    implementation(platform("${TV_COMPOSE_BOM}"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("${TV_MATERIAL}")
    implementation("${TV_ACTIVITY_COMPOSE}")
    implementation("${TV_COROUTINES}")
    implementation("${TV_ZXING}")
}`);
}
writeFileSync(gradleFile, gradle);

// ── Root build script: the Kotlin line (template's for a phone, TV_KOTLIN plus the Compose
// compiler plugin for a TV build).
{
  const rootGradleFile = join(srcTauri, 'gen', 'android', 'build.gradle.kts');
  let root = readFileSync(rootGradleFile, 'utf8');
  const eol = root.includes('\r\n') ? '\r\n' : '\n';
  root = root.split(/\r?\n/).filter(line => !line.trimEnd().endsWith(GRADLE_TAG)).join(eol);
  const kotlinLine = /^( *)classpath\("org\.jetbrains\.kotlin:kotlin-gradle-plugin:[^"]+"\)/m;
  if (!kotlinLine.test(root)) throw new Error('build.gradle.kts: no kotlin-gradle-plugin classpath');
  const version = TV_BUILD ? TV_KOTLIN : TEMPLATE_KOTLIN;
  root = root.replace(kotlinLine, (match, indent) => `${indent}classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${version}")`
    + (TV_BUILD ? `${eol}${indent}classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${TV_KOTLIN}") ${GRADLE_TAG}` : ''));
  writeFileSync(rootGradleFile, root);
}

// ── Maven Central through Google's copy first. At busy times Maven Central answers GitHub's
// runners with 429 Too Many Requests and the build fails while resolving its plugins; the copy
// serves the same artifacts. Maven Central stays as the fallback after it.
{
  const androidDir = join(srcTauri, 'gen', 'android');
  const mirror = (indent, eol) => `${indent}maven("${MAVEN_CENTRAL_MIRROR}") ${GRADLE_TAG}${eol}`;
  for (const file of [join(androidDir, 'build.gradle.kts'), join(androidDir, 'buildSrc', 'build.gradle.kts')]) {
    let text = readFileSync(file, 'utf8');
    const eol = text.includes('\r\n') ? '\r\n' : '\n';
    // Only this step's own lines go: the root script also holds the Kotlin step's tagged line.
    text = text.split(/\r?\n/).filter(line => !(line.includes(MAVEN_CENTRAL_MIRROR) && line.trimEnd().endsWith(GRADLE_TAG))).join(eol);
    if (!/^ *mavenCentral\(\)/m.test(text)) throw new Error(`${file}: no mavenCentral() to put the mirror before`);
    text = text.replace(/^( *)mavenCentral\(\)/gm, (match, indent) => `${mirror(indent, eol)}${match}`);
    writeFileSync(file, text);
  }
  // buildSrc resolves its own plugins (kotlin-dsl) through the plugin portal, which sends the
  // Kotlin artifacts on to Maven Central: the copy goes first there too. The template has no
  // settings file in buildSrc; one this script did not write is left alone.
  const buildSrcSettings = join(androidDir, 'buildSrc', 'settings.gradle.kts');
  if (!existsSync(buildSrcSettings) || readFileSync(buildSrcSettings, 'utf8').includes(GRADLE_TAG)) {
    writeFileSync(buildSrcSettings, [
      `pluginManagement { ${GRADLE_TAG}`,
      `    repositories { ${GRADLE_TAG}`,
      `        maven("${MAVEN_CENTRAL_MIRROR}") ${GRADLE_TAG}`,
      `        gradlePluginPortal() ${GRADLE_TAG}`,
      `    } ${GRADLE_TAG}`,
      `} ${GRADLE_TAG}`,
      '',
    ].join('\n'));
  } else {
    throw new Error(`${buildSrcSettings}: exists without this script's tag; ${REGENERATE}`);
  }
}
console.log(`[patch-gen] gradle: dependencies (verifier ${verifier.version}), signing, lint baseline, beta build, release symbols stripped, optional features check${TV_BUILD ? ', TV screens' : ''}`);
