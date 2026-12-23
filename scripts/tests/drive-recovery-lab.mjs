import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { basename, delimiter, dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const [cacheRoot, ...requestedTests] = process.argv.slice(2);
if (!cacheRoot) throw new Error('Usage: node scripts/tests/drive-recovery-lab.mjs <Gradle modules-2/files-2.1> [TestClass...]');
const tests = requestedTests.length ? requestedTests : [
    'DriveRecoveryPublisherTest', 'DriveRecoveryReceiverTest', 'BackupCatalogTest', 'BackupCryptoTest',
    'BackupFormatTest', 'BackupHistoryTest', 'PortableBackupEnvelopeTest', 'DriveRecoveryHttpTest',
    'DriveRecoveryLocalStateTest',
];
if (tests.some(name => !/^[A-Za-z][A-Za-z0-9]*Test$/.test(name))) throw new Error('Invalid test class');

const root = realpathSync(fileURLToPath(new URL('../..', import.meta.url)));
const cache = realpathSync(cacheRoot);
const source = join(root, 'app/src/main/java/com/nuvio/tv');
const backup = join(source, 'core/backup');
const testSource = join(root, 'app/src/test/java/com/nuvio/tv/core/backup');

function jar(group, artifact, version) {
    const folder = join(cache, group, artifact, version);
    const matches = readdirSync(folder, { recursive: true }).filter(path => basename(path) === `${artifact}-${version}.jar`);
    if (matches.length !== 1) throw new Error(`Expected one cached JAR for ${group}/${artifact}/${version}`);
    return join(folder, matches[0]);
}

function declaration(path, pattern) {
    const matches = [...readFileSync(join(source, path), 'utf8').matchAll(pattern)];
    if (matches.length !== 1) throw new Error(`Source declaration changed in ${path}`);
    return matches[0][0].trim();
}

const kotlin = (artifact, version = '2.3.0') => jar('org.jetbrains.kotlin', `kotlin-${artifact}`, version);
const kotlinx = (artifact, version) => jar('org.jetbrains.kotlinx', `kotlinx-${artifact}-jvm`, version);
const stdlib = kotlin('stdlib');
const annotations = jar('org.jetbrains', 'annotations', '23.0.0');
const compiler = [kotlin('compiler-embeddable'), kotlin('script-runtime'), kotlin('reflect', '1.6.10'),
    kotlin('daemon-embeddable'), kotlinx('coroutines-core', '1.8.0'), stdlib, annotations];
const libs = [stdlib, annotations, kotlinx('coroutines-core', '1.10.2'), kotlinx('serialization-core', '1.9.0'),
    kotlinx('serialization-json', '1.9.0'), jar('org.json', 'json', '20250517'), jar('junit', 'junit', '4.13.2'),
    jar('org.hamcrest', 'hamcrest-core', '1.3'), jar('com.squareup.okhttp3', 'okhttp-jvm', '5.3.2'),
    jar('com.squareup.okio', 'okio-jvm', '3.17.0')];
const restoreChecks = tests.includes('BackupRestoreChecksTest');
if (restoreChecks) {
    libs.push(jar('androidx.datastore', 'datastore-preferences-core-jvm', '1.1.1'));
    if (!process.env.DANPLUS_ANDROID_FIXTURE) {
        throw new Error('BackupRestoreChecksTest requires DANPLUS_ANDROID_FIXTURE pointing to cached android.jar');
    }
    libs.push(realpathSync(process.env.DANPLUS_ANDROID_FIXTURE));
}

const scratch = mkdtempSync(join(root, '.drive-recovery-lab-'));
function bridge(file, pkg, code) {
    const path = join(scratch, `${file}.kt`);
    writeFileSync(path, `package ${pkg}\n\n${code}\n`);
    return path;
}

function java(classpath, entry, ...args) {
    const result = spawnSync('java', ['-XX:-UsePerfData', `-Djava.io.tmpdir=${scratch}`, '-cp', classpath.join(delimiter), entry, ...args], {
        cwd: root, stdio: 'inherit',
    });
    if (result.error) throw result.error;
    if (result.status !== 0) throw new Error(`${entry} exited with ${result.status}`);
}

try {
    // Copy just the declarations used by the real catalog from Android-dependent files.
    const cinema = declaration('data/local/CinemaSettingsStore.kt', /^internal const val CINEMA_SETTINGS_STORE = "[^"\r\n]+"/gm);
    const supporterStore = declaration('data/local/SupporterMarkerStore.kt', /^\s*const val STORE = "[^"\r\n]+"/gm);
    const supporterTier = declaration('data/local/SupporterMarkerStore.kt', /^\s*const val KEY_TIER = "[^"\r\n]+"/gm);
    const font = declaration('core/player/ImportedSubtitleFonts.kt', /^\s*const val SELECTION_KEY = "[^"\r\n]+"/gm);
    const realDebridDevicePrefix = declaration('core/debrid/RealDebridAuth.kt', /^internal const val REAL_DEBRID_DEVICE_PREFIX = "[^"\r\n]+"/gm);
    const keys = declaration('core/sync/ProfileSettingsSyncService.kt', /^internal val localOnlyPlayerProfileSettingsKeys = setOf\(.*?^\)/gms);
    const askCodec = declaration('core/scout/ask/AskKeyVault.kt', /^data class AskKeys[\s\S]*?(?=^\/\*\* AI keys)/gm);
    const sources = [
        bridge('Local', 'com.nuvio.tv.data.local', `${cinema}\nobject SupporterMarkerStore {\n${supporterStore}\n${supporterTier}\n}`),
        bridge('Fonts', 'com.nuvio.tv.core.player', `object ImportedSubtitleFonts {\n${font}\n}`),
        bridge('RealDebrid', 'com.nuvio.tv.core.debrid', realDebridDevicePrefix),
        bridge('SyncKeys', 'com.nuvio.tv.core.sync', keys),
        bridge('AskCodec', 'com.nuvio.tv.core.scout.ask', `import kotlinx.serialization.json.*\n\n${askCodec}`),
        bridge('Config', 'com.nuvio.tv', 'object BuildConfig { const val SCOUT_ENABLED = true }'),
        join(source, 'core/player/CinemaPreferences.kt'),
        join(source, 'core/party/PartyAvatars.kt'),
        join(source, 'core/scout/ask/AskModels.kt'),
        ...['BackupCatalog', 'BackupCrypto', 'BackupFormat', 'BackupHistory', 'BackupSupporter', 'PortableBackupEnvelope']
            .map(name => join(backup, `${name}.kt`)),
        join(backup, 'OnlineBackupDocument.kt'),
        join(backup, 'PortableKeys.kt'),
        join(backup, 'OnlineRestoreJournal.kt'),
        ...readdirSync(backup).filter(name => /^DriveRecovery.*\.kt$/.test(name)).map(name => join(backup, name)),
        ...tests.map(name => join(testSource, `${name}.kt`)),
    ];
    if (restoreChecks) {
        // The JVM tests call writeWhole with an injected replacement. OS calls require an Android device.
        sources.push(join(backup, 'BackupRestoreChecks.kt'), join(backup, 'BackupPreferenceValues.kt'));
    }
    const output = join(scratch, 'lab.jar');
    java(compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
        '-classpath', libs.join(delimiter), '-d', output, ...sources);
    java([output, ...libs], 'org.junit.runner.JUnitCore', ...tests.map(name => `com.nuvio.tv.core.backup.${name}`));
} finally {
    const target = realpathSync(scratch);
    if (dirname(target) !== resolve(root) || !/^\.drive-recovery-lab-[A-Za-z0-9]+$/.test(basename(target))) {
        throw new Error('Unexpected LAB output path');
    }
    rmSync(target, { recursive: true });
}
