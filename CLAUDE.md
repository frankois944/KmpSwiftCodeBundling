# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What this project is

`KmpSwiftCodeBundling` is a Gradle plugin that lets a Kotlin Multiplatform module ship handwritten
**Swift** code inside the Kotlin/Native framework it produces. It is a standalone reimplementation of
[SKIE's Swift code bundling](https://skie.touchlab.co/features/swift-code-bundling) and of its
[Swift compiler options](https://skie.touchlab.co/configuration/swift-compiler).

SKIE itself is the reference implementation and is usually cloned next to this repo (`../SKIE`).
It is Apache 2.0, Copyright 2023 Touchlab — **any file that derives code or documentation from it
must carry the attribution header** (see an existing one for the shape) and be listed in `NOTICE`.
When a behaviour is unclear, read SKIE's source rather than guessing — most of the design decisions
here were taken by reading `SKIE/skie-gradle/plugin-impl/.../switflink/` and
`SKIE/kotlin-compiler/linker-plugin/.../entrypoint/`.

Plugin coordinates: `io.github.frankois944.kmpSwiftCodeBundling` (this string is the plugin id, the
Maven group, the compiler plugin id and the Kotlin package — they must stay identical, see
`plugin-build/gradle.properties`).

## Layout

Composite build: the plugin lives in the included build `plugin-build/`, the consumer that exercises
it is `example/`.

- `plugin-build/plugin` — the Gradle plugin. Sources are under `src/main/java/` (template quirk,
  not Java). Depends on the Kotlin Gradle Plugin as `compileOnly`.
- `plugin-build/compiler-plugin` — a Kotlin/Native **compiler** plugin, loaded inside the compiler
  (project `:compiler-plugin-kotlin-2.5`).
  It must never see a Gradle class; `kotlin-native-compiler-embeddable` and the stdlib are
  `compileOnly` so nothing is bundled.
- `example` — KMP module producing the `ExampleKit` framework for `iosArm64`, `iosSimulatorArm64`
  and `iosX64`, assembled into an XCFramework, with Swift in `src/commonMain/swift` and
  `src/iosMain/swift`.
- `example-toolchain` — the same feature under the Kotlin Toolchain, and no Gradle at all: a
  `project.yaml` with a `shared` lib and an `ios/app`, both declaring `iosArm64` and
  `iosSimulatorArm64`. Not a Gradle project, not in `settings.gradle.kts`, and `toolchainTest`
  builds it as it stands, so the YAML a consumer copies is the YAML that is tested.

Tests come in three layers, all under `plugin-build/plugin`:

| Task | What it covers | Where it runs |
| --- | --- | --- |
| `-p plugin-build :compiler-plugin-kotlin-2.5:test` | The pure parts of the compiler plugin — source discovery, klib bundling and unpacking, work layout, output file map, module map, stale intermediates, framework layout, target triple | any host |
| `test` | Unit tests and TestKit functional tests of the Gradle plugin | any host |
| `integrationTest` | Links real Apple frameworks, four platforms, static, XCFramework, incremental, the compiler plugin alone with no Gradle plugin, coexistence with the real SKIE and Compose Multiplatform | macOS with Xcode |
| `kotlinVersionTest` | Links with every supported Kotlin version | macOS, downloads one Kotlin/Native toolchain per version, CI runs it on `main` only |
| `toolchainTest` | The real Kotlin Toolchain CLI over `example-toolchain/` and two fixtures: the published compiler plugin resolved by coordinates from `mavenLocal`, the Swift into the klib and into the framework | macOS with Xcode, downloads the CLI distribution and a JRE, CI runs it on `main` only |

The compiler plugin's own tests compile against one variant (the newest); the tested code is
identical in all of them. The logic they cover is deliberately extracted into `BundledSwiftSources`,
`SwiftBundlingKlibStep`, `BundledSwiftUnpacking`, `SwiftBundlingWorkLayout`, `SwiftOutputFileMap`,
`BundledSwiftModuleMap` and `SwiftIntermediates` so it can be tested without a compiler — three past
bugs lived there.

`KotlinToolchainStyleIntegrationTest` is the one that proves the compiler half stands on its own: it
applies no plugin of ours, passes the compiler plugin jar to the Kotlin/Native compilation with
`-Xplugin=` and checks the Swift reaches the klib and then the framework. Note *where* it passes it:
the Kotlin Gradle Plugin hands a compilation's free compiler arguments to its link task too, so
setting them on the link task as well would pass every option twice and fail the link.

`toolchainTest` is the only lot that drives a build tool other than Gradle. It resolves
`org.jetbrains.kotlin:kotlin-cli:<version>:dist@tgz` from JetBrains' own repository (declared in
`plugin-build/settings.gradle.kts` behind an `exclusiveContent` filter, so nothing else is ever
looked up there), unpacks it with `tar` - `tarTree` on a few hundred megabytes of jars costs minutes
- and runs `/bin/sh <dist>/bin/launcher.sh`, which is how the official `kotlin` wrapper runs it too.
`ToolchainProject` writes the wrapper the CLI insists on finding in `KOTLIN_CLI_WRAPPER_PATH`,
pins `settings.kotlin.version` in the fixtures so the Kotlin version - and with it the compiler
plugin artifact - never depends on the toolchain's own default, and looks the outputs up by name,
the task output layout being the toolchain's business. Only one variant is published to `mavenLocal`
for it: the one matching the pinned Kotlin version.

The end-to-end case is `example-toolchain/`, copied in and given a `mavenLocal` repository - the one
line that separates what is tested from what a consumer copies. Every framework task of its app is
run, device and simulator: the toolchain links one framework per platform, each from a Swift
compilation of its own, and the device slice is the one a release ships. The frameworks are found by
name, so the test skips the ones under the work directory - the flat copy swiftc compiles against is
a `KotlinModules.framework` too. Nothing else is rewritten, so the
example has to pin the Kotlin version and the plugin version this build produces;
`ToolchainExampleConsistencyTest` checks that in the `test` lot, on every host, because
`toolchainTest` itself only runs on macOS on `main` and a release bump would otherwise leave the
example pinning an artifact that does not exist. The two fixtures that remain in
`KotlinToolchainIntegrationTest` are the cases an example cannot state: one module, and a
deliberately wrong artifact.

Three facts about the toolchain the fixtures depend on, all read from its sources:

- A `kmp/lib` is the module that carries Swift; the only framework the toolchain links is
  `KotlinModules.framework`, built **for an `ios/app` module** out of that module and its
  dependencies. So the end-to-end fixture needs two modules, and the test runs the framework task
  alone (`kotlin task :app:framework…`) - everything after it is Xcode compiling the app.
- The compiler plugin has to be declared in **every** module it should act on: in the `kmp/lib` for
  the klib, in the `ios/app` for the link. There is no project-wide application.
- `NativeCompileKlibTask` **skips a compilation that has no `.kt` file**, and the toolchain passes
  sources as individual files. That is what keeps an `ios/app`'s mandatory `src/main.swift` out of
  the bundle - and the trap: a Kotlin file in that module's `src` would make the entry point
  collected and compiled into the framework. The test asserts the symbol is *absent*.

`kotlinVersionTest` is the only one that resolves the plugins from a repository instead of the
classpath TestKit injects — the only way to vary the Kotlin version, and the same path a consumer
takes. It also exercises the *Gradle* plugin against each KGP, which is why the plugin compiles
against the oldest supported KGP (`kotlin-gradle-plugin-min` in the catalog) rather than the newest.

A skipped integration test is not a passing one — the platform tests skip themselves when their SDK
is missing, so check the counts in the report, not just the build result.

The two modules share constants by **duplication**, not by a common module: `SwiftBundling` (Gradle
side) and `SwiftBundlingPluginIds` (compiler side), plus `KLIB_SWIFT_DIRECTORY` on both. Change one,
change the other - `SharedConstantsTest` reads them back out of the embedded jars by reflection and
fails if they drift, which is the only thing that makes the duplication safe. It counts the shared
constants, so a renamed one fails there too rather than quietly leaving the comparison.

## Commands

```bash
# build the plugin and run it end to end (macOS + Xcode required)
./gradlew :example:linkDebugFrameworkIosSimulatorArm64

# plugin checks only — works on Linux/CI
./gradlew -p plugin-build check validatePlugins

./gradlew reformatAll   # ktlint across both builds
./gradlew preMerge      # everything
```

Verifying that bundling actually worked (a green build proves nothing — the pipeline silently does
nothing when it finds no Swift):

```bash
F=example/build/bin/iosSimulatorArm64/debugFramework/ExampleKit.framework
nm -gU "$F/ExampleKit" | grep SwiftGreeter
ls "$F/Modules/ExampleKit.swiftmodule"
grep "module ExampleKit.Swift" "$F/Modules/module.modulemap"
cat example/build/bin/*/swift-code-bundling/*/logs/swiftc.log   # the swiftc command line
```

## CI

Two workflows, and what each can check depends on its runner:

- `pre-merge.yaml` — the `plugin` job, on Linux, runs `-p plugin-build check validatePlugins`, which
  covers the Gradle plugin, the compiler plugin of every supported Kotlin version, and the POMs the
  four jars are published with: `verifyCompilerPluginPoms` is hooked into `:plugin:check` and reads
  the generated POMs, because a POM Maven Central refuses would otherwise only surface at release
  time, after `publishPlugins` has taken the version on the Portal. The `example` job, on macOS,
  links the real frameworks. `kotlinVersionTest` and `toolchainTest` each cost a toolchain download,
  so they run on `main` - and `toolchainTest` also on a pull request that touches what it covers
  (`example-toolchain/`, the compiler plugin, its own harness, the catalog), decided from a
  `git diff` against the base commit, which is why that job checks out the full history.
  Both jobs end with a `Keep the test reports` step behind `if: failure()`, because a failing test
  keeps its cause in two places that a runner takes with it: the HTML report, and - for a TestKit
  test - the message of the `UnexpectedBuildFailure`, which holds the whole output of the build it
  ran, `forwardOutput()` going to a stdout Gradle captures rather than prints. The message reaches
  the console only because `allprojects` in `plugin-build/build.gradle.kts` sets every `Test` task's
  `exceptionFormat` to `FULL`; Gradle's default prints the exception's name and line and drops it. A
  `kotlinVersionTest` failure on `main` once left behind nothing but
  `UnexpectedBuildFailure at KotlinVersionIntegrationTest.kt:63` - the run before and the run after
  were green, and the cause is still unknown.
- `publish-plugin.yaml` — on a tag: `preMerge`, then the Plugin Portal, then Maven Central, in that
  order on purpose. It runs on Linux, so it refuses a tag that is not an ancestor of `main`: the
  macOS lanes gate `main` only, and neither repository gives a version back. It also has a
  `workflow_dispatch` taking a tag, which runs the Central half **alone**. That exists because
  re-running the tag's own job cannot: `publishPlugins` refuses a version the Portal already holds,
  and the Central step sits behind `if: success()`. Central, unlike the Portal, gives a version back
  when a deployment fails validation, so the retry is always worth having.

`preMerge` in the root `build.gradle.kts` names the four `:compiler-plugin-kotlin-*:check` tasks
explicitly - `:plugin:check` builds those jars, since it embeds them, but runs none of the compiler
plugin's own tests.

`renovate.json` at the root is the **only** Renovate config file, and has to stay that way:
Renovate uses the first file it finds from its own list and ignores the rest, and the root file is
first on it. The template also shipped a `.github/renovate.json`, whose `labels` had therefore never
applied to anything - it is folded in here and gone.

That file carries two things the Kotlin Toolchain path needs. A `packageRules` entry pointing
`org.jetbrains.kotlin:kotlin-cli` at JetBrains' own server, without which the catalog's
`kotlinToolchain` could never be bumped - it is published nowhere else. And a `customManagers` entry
rewriting `settings.kotlin.version` in `example-toolchain/*/module.yaml`, under the depName the
catalog's Kotlin entries resolve to, so a Kotlin bump carries the example along in the same pull
request instead of failing `ToolchainExampleConsistencyTest` on it. That covers a patch bump only: a
*minor* bump also changes the artifact the example asks for, which no manager can invent - it does
not exist until this repository builds it (see "Adding a Kotlin version"). Validate a change to that
file from the repository root with `npx --yes --package renovate@latest renovate-config-validator`,
and note both traps: unpinned, the command resolves an old Renovate that does not know
`managerFilePatterns` and rejects the file; and naming the file as an argument makes the validator
check it *as global config* rather than as repository config, which is not the same set of rules. It
finds `renovate.json` on its own.

## How the feature works

Four steps. The first two exist twice — once in Gradle, once in the compiler — and the last two only
in the compiler:

1. **Collecting the sources.** `processSwiftSources<Target>` (Gradle) collects
   `src/<sourceSet>/swift/**/*.swift` for a compilation, or `BundledSwiftSources` (compiler plugin)
   collects the `*.swift` sitting beside the Kotlin of every source root the compiler was given.
   Both reject duplicate file names (Swift requires unique file names within a module, whatever the
   path).
2. **Putting them in the klib**, under `default/swift-code-bundling/swift`, so they travel with the
   published module: the Kotlin compile task's `doLast` (Gradle), or `SwiftBundlingKlibStep`
   (compiler plugin). Neither is a task of its own, because the klib *is* the compile's output - on
   the Gradle side a `doLast`, on the compiler side a disposable registered on the plugin registrar,
   which the compiler runs at the end of the compilation. The compiler-side step handles a klib that
   is a zip as well as one that is a directory, and recognises a klib by its manifest - it is handed
   every compilation of a module, an executable's among them.
3. `BundledSwiftUnpacking` (compiler plugin) — extracts the bundled Swift back out of every klib
   the binary links against, prefixing file names with their origin to keep them unique. It reads
   the libraries from the `CompilerConfiguration` (`linkedLibraryPathsKey` / `includedLibraryPathsKey`,
   renamed in 2.4, hence the compat typealiases) and unpacks them into `unpacked-swift` inside the
   work directory, so no Gradle task stands between the klibs and `swiftc`. The naming — `<origin>/bundled.<origin>.<Source>.swift`
   — is the contract: those relative paths are the keys of the Swift output file map.
4. `LinkerPhase` interception (compiler plugin) — runs `swiftc`, adds the resulting object file to
   the ones the native linker receives, then installs `.swiftmodule`, `-Swift.h` and the
   `module <Name>.Swift` entry into the framework.

The compiler plugin is given **no path at all**: `SwiftBundlingWorkLayout.forFramework` derives the
work directory from the framework's output path, as a sibling of the directory the framework is
written to — `build/bin/<target>/swift-code-bundling/<binary>/`. Beside it and never inside it,
because that directory is `KotlinNativeLink`'s output directory and the task is `@CacheableTask`:
incremental Swift state left there would be stored in the build cache and restored stale. This is
also what lets the same jar work under a build tool that can only pass static strings as options.

### Which half runs where

The Gradle plugin puts the compiler plugin on the **link** task's plugin classpath only, so steps 1
and 2 never run twice: inside a Gradle build the compiler plugin is not even loaded while the klib is
compiled. A build tool that passes the plugin to every Kotlin/Native invocation - the Kotlin
Toolchain does, and so does `KotlinToolchainStyleIntegrationTest` - gets all four steps from the
compiler alone, with no build-tool support beyond `-Xplugin=`.

Nothing tells the plugin which case it is in: it reads what the compiler is producing. A klib output
means steps 1 and 2, a framework output means 3 and 4.

### Phase interception

`PhaseBodyInterception` replaces the private `$op` field of a Kotlin/Native phase singleton with a
wrapper delegating to the original body. This is what makes a **single** link possible; without it
you would have to link twice (once to get the Objective-C header, once to link the Swift).

Two phases are wrapped:

- `LinkerPhase` — always, to add the Swift object file.
- `CodegenPhase` — only when `enableRelativeSourcePathsInDebugSymbols` is on.

The phase is global and shared by every compilation in the same daemon, so the wrapper captures
nothing compilation-specific: it reads what to do from the `CompilerConfiguration` of the running
compilation, under a key stored *inside the installed wrapper* so that two copies of the plugin
loaded by different class loaders agree on where to look. Everything is erased to `Any` because the
two phases have unrelated context and input types.

### Coexistence with SKIE

There is none: SKIE compiles Swift into the framework exactly the way this plugin does, so whenever
SKIE is active `SwiftCodeBundlingConfigurator.configure` logs a warning and registers nothing.

`SkieDetection` reads SKIE by reflection — it is not on the classpath here and must not be — and
returns one of three states:

| State | What SKIE is doing | This plugin |
| --- | --- | --- |
| `INACTIVE` | not applied, or `skie { isEnabled = false }` | runs |
| `BUNDLING_SWIFT` | applied, defaults | stands down |
| `GENERATING_SWIFT_ONLY` | `skie { swiftBundling { enabled = false } }` | stands down |

**`skie { swiftBundling { enabled = false } }` does not make room for us**, which is the
counter-intuitive part. In SKIE that flag only guards `processSwiftSources` (an `onlyIf` in
`SwiftBundlingConfigurator`) and therefore what `LoadCustomSwiftSourceFilesPhase` finds: SKIE stops
reading `src/<sourceSet>/swift`, but its `LinkerPhaseInterceptor` still runs `swiftc` over the Swift
it generates, and `GenerateModulemapFilePhase.ForFramework` still *rewrites* the framework module map
with its own `module <Name>.Swift`. Two overlay modules of the same name cannot coexist, so the state
only changes the wording of the warning. What does clear the way is `skie { isEnabled = false }`,
which makes `SkieGradlePluginApplier.configureSkieCompilerPlugin` return before adding SKIE's
compiler plugin at all.

Read through the public `skie` extension (`SkieExtension.isEnabled`,
`SkieExtension.swiftBundling.enabled`, both `Property<Boolean>`), after evaluation, when SKIE reads
it too. Anything unreadable — an unknown SKIE version — counts as SKIE bundling, so the plugin steps
aside rather than fights it. Note the getter names: Kotlin compiles `val isEnabled` to `isEnabled()`,
not `getIsEnabled()`.

Tested at three levels. `SkieDetectionTest` drives the states through a stub in `co.touchlab.skie`
mirroring SKIE's extension, and `SwiftCodeBundlingFunctionalTest` through a `buildSrc` plugin
carrying SKIE's id — both fast, neither proof that SKIE still looks like that.
`SkieCoexistenceIntegrationTest` is: it applies the real SKIE (version in the catalog, passed in as
the `skieVersion` system property) and links the framework, checking who bundled the Swift by
looking for the symbol in the binary and for this plugin's `work/logs/swiftc.log`. It is also what
would catch SKIE renaming those properties — the detection would silently fall back to
`BUNDLING_SWIFT`, and only `takes over when skie is disabled` would fail.

Bumping the catalog's `skie` version means checking it still supports the catalog's `kotlin`
version: SKIE fails the build rather than loading when it does not.

## Traps — do not reintroduce these

- **`compilation.allKotlinSourceSets` fills in progressively.** Reading it eagerly returns an empty
  set and `processSwiftSources` silently becomes NO-SOURCE. It is read through a `project.provider {}`
  to defer resolution. SKIE uses its `forAll` callback for the same reason.
- **Never realize other plugins' tasks from inside a `configureEach`.** The XCFramework tasks are
  resolved in `configure()`, before any callback: Compose Multiplatform configures every
  `XCFrameworkTask` with a `kotlin.targets.configureEach`, which Gradle refuses from inside our own
  callback on that collection, and the whole project fails to configure (`ComposeResourcesIntegrationTest`).
- **`KotlinNativeCompile.outputFile` is a `Provider<File>`**, not a `Provider<FileSystemLocation>`,
  so Gradle cannot infer the producing task from it — `dependsOn(compileTaskProvider)` is explicit.
- **Swift runtime linker arguments are required**, otherwise a dynamic framework cannot find
  libswift: `-L <toolchain>/lib/swift/<platformName>`, `-L <sysroot>/usr/lib/swift`,
  `-rpath /usr/lib/swift` (SKIE's `ConfigureSwiftSpecificLinkerArgsPhase`).
- **swiftc reads the framework while it is being built.** It compiles the bundled code as an overlay
  of the framework's Clang module (`-import-underlying-module`), so it gets a *flat copy* holding
  only the headers, the module map and the apinotes, never the real framework — otherwise the
  `module <Name>.Swift` entry we append would be read back as an input.
- **The `.apinotes` must be in that copy**, or Swift sees the prefixed Objective-C names
  (`ExampleKitGreeting`) instead of the Kotlin ones (`Greeting`).
- **macOS frameworks are versioned bundles** (`Versions/A`); every other Apple platform is flat.
- **`-Xdebug-prefix-map` needs the `CodegenPhase` workaround.** A non-empty prefix map when
  `NativeGenerationState.debugInfo` is first created makes the binary lose its links to the Kotlin
  sources. `RelativeSourcePathsWorkaround` empties the map, touches `debugInfo`, restores it. Never
  ship the option without it.
- **A near-empty `ExampleKit-Swift.h` is not a bug.** Only `@objc` members of `NSObject` subclasses
  reach Objective-C - in the example, `ObjCFriendlyGreeter` and nothing else. The enums and the
  extensions are missing from that header by design; Swift consumers `import ExampleKit` and get
  them from the overlay module.

## Configuration cache

Supported, and the report attributes nothing to this plugin — no problems, no configuration-time
inputs. What keeps it that way, none of it accidental:

- Task actions added with `doLast` hold **plain values**, never a `Project`, a `Task` or a KGP model
  object: `MergeBundledSwiftIntoFatFramework` takes `File`s and a `List<FatFrameworkSlice>` of
  strings, `BundleSwiftSourcesIntoKlib` takes providers that resolve to files.
- `appleTargets` is keyed by `KonanTarget.name`, because `KonanTarget` instances do not survive
  serialization.
- The XCFramework detection matches output paths instead of calling
  `taskDependencies.getDependencies()`, which is forbidden under the configuration cache.
- `gradle.taskGraph.whenReady` is fine — SKIE uses it for the same purpose.

Two tests guard it: `reuses the configuration cache` (functional, any host) and
`bundles the swift again with the configuration cache reused` (integration, macOS) — the second is
the one that matters, because it proves the Swift still reaches the framework in a build where
configuration never ran.

**A `clean` invalidates the entry, and that is not ours to fix.** The Kotlin Gradle Plugin reads the
path of `<Framework>.framework.dSYM` at configuration time (`FrameworkDsymLayout`), so removing the
outputs is a configuration input change: `Calculating task graph as configuration cache cannot be
reused because the file system entry '…ExampleKit.framework.dSYM' has been removed`. Check the
report's input traces before assuming a cache miss belongs to this plugin — the report lives at
`build/reports/configuration-cache/*/*/configuration-cache-report.html`, and its embedded JSON names
the class that registered every input.

## Kotlin version coupling

The compiler plugin uses Kotlin/Native internals, so a jar built against one Kotlin version will not
run inside another — source compatibility is not enough. The same sources are compiled once per
Kotlin version, and **every one of those jars is embedded in the Gradle plugin's jar**:

- `plugin-build/compiler-plugin/src/common` — everything.
- `src/konan-2.2`, `src/konan-2.4`, `src/registrar-2.2`, `src/registrar-2.3` — only the names
  JetBrains renamed, as typealiases. Two independent axes: the registrar changed in 2.3, the
  Kotlin/Native config types in 2.4. Kotlin 2.5 renamed nothing we use and compiles the same
  directories as 2.4, plus the `MessageCollectorAccess` opt-in in its build file (see the table).
- One Gradle project per variant, named after the jar it produces:
  `:compiler-plugin-kotlin-2.5` (directory `plugin-build/compiler-plugin`, deliberately neutral)
  owns the sources, the tests and the detekt/ktlint configuration; `:compiler-plugin-kotlin-2.2`,
  `:compiler-plugin-kotlin-2.3` and `:compiler-plugin-kotlin-2.4` point their source directories back
  at it and compile the same files against an older compiler. Their linter tasks are disabled, so the shared files are never read by
  two projects at once.
- **Shipping:** `:plugin`'s `embedCompilerPlugins` task copies the four jars into its generated
  resources as `io/github/frankois944/kmpSwiftCodeBundling/compiler-plugins/compiler-plugin-kotlin-<variant>.jar`
  and fails if one is missing. At run time `CompilerPluginJar` maps `project.getKotlinPluginVersion()`
  to a variant (anything newer than the last known one falls back to it), and the
  `extractSwiftCodeBundlingCompilerPlugin` task copies that jar to
  `build/swift-code-bundling/compiler-plugin/`, from where it goes into every link task's
  `compilerPluginClasspath`. The task is registered in `configure()`, never from a link task's
  configuration action, and hashes the resource so a rebuilt plugin at the same version refreshes it.
- **Why embedded:** 0.2.0 published only the Gradle plugin (`publishPlugins` touches `:plugin`
  alone) while the plugin *resolved* the variant as a dependency, so every consumer failed with
  `Could not find …:compiler-plugin-kotlin-2.4:0.2.0`. The tests never saw it, because they all
  resolved the variants from `mavenLocal` or the included build. Publishing them to the Plugin Portal
  would not have helped either (that repository is usually declared for plugins only). With the jars
  inside the plugin a consumer resolves one artifact, and the two halves cannot drift apart. The
  invariant is **the Gradle plugin never resolves a compiler-plugin jar from a repository** — not
  that the jars go unpublished.
- **Each variant knows which Kotlin it was built for.** Its project generates
  `io/github/frankois944/kmpSwiftCodeBundling/compiler/built-against.properties` (a `WriteProperties`
  task, `kotlinVersion=<the compiler it compiles against>`), and `CompilerVersionGuard` compares it
  with `KotlinCompilerVersion.getVersion()` at load time: same minor, silence; a compiler **older**
  than the build, an error naming the artifact to use instead, and nothing is registered, because a
  plugin that went on to wrap a phase it was not built against would bury that message under a
  `NoSuchMethodError`; a compiler **newer**, only a warning - the Gradle plugin hands the newest build
  it has to an unknown Kotlin on purpose, and failing there would break every build on a
  just-released Kotlin. `KotlinCompilerVersion.VERSION` is a Java field read from
  `/META-INF/compiler.version` at class initialization, not a compile-time constant, so it only ever
  gives the *running* version - hence the generated resource.
- **Also published, since 0.4.0:** the four jars go to Maven Central as
  `io.github.frankois944.kmpSwiftCodeBundling:compiler-plugin-kotlin-<variant>`, because a build tool
  that is not Gradle takes a compiler plugin by coordinates and nothing else (the Kotlin Toolchain's
  `dependency:`). Each `:compiler-plugin-kotlin-*` project applies `com.vanniktech.maven.publish`
  with its own `coordinates(...)`; the POM comes from the `POM_*` properties in
  `plugin-build/gradle.properties`, and `signAllPublications()` is conditional on a signing key being
  present so `publishToMavenLocal` works without GPG — which is how the Toolchain path is tried
  locally. The release workflow uploads them **after** `publishPlugins`: neither repository accepts a
  version twice, and a burnt Central version would cost a release. It uses
  `publishAndReleaseToMavenCentral`, so a deployment is released without a click - but the step goes
  green when Central *accepts* the upload, and validation happens afterwards, on their side. 0.4.0
  failed there with `Could not find a public key by the key fingerprint`: the signing key's **public**
  half has to be on a keyserver Central supports (`gpg --keyserver keyserver.ubuntu.com --send-keys`),
  or every signature in the deployment is invalid. Nothing is burnt when that happens - a failed
  deployment publishes nothing, so the same version can be uploaded again once the key is there. Keep `embedCompilerPlugins` as it
  is; the jars have to be in both places.
- Do not declare an explicit `dependencySubstitution` in the root `settings.gradle.kts`: declaring
  one disables the automatic substitution, and with it the lookup that lets `:example` apply the
  Gradle plugin by id.

Adding a Kotlin version means: a catalog entry; pointing the owner project (`compiler-plugin/`) at
the new compiler and renaming it after the new jar in `plugin-build/settings.gradle.kts`, while the
previous newest gets a thin project of its own (copy one, adjust its version and compat directories);
the owner's new name in the root `reformatAll` and its `check` in the root `preMerge`; an entry in
`compilerPluginVariants` in `plugin-build/plugin/build.gradle.kts`;
`CompilerPluginJar.NEWEST_SUPPORTED_MINOR` (the mapping is derived from it); the README table; and a
new compat directory only if something was renamed. A
new version needs its own jar even when nothing was renamed: the jars are not binary compatible.
What changed so far:

| API | Change |
| --- | --- |
| `SimpleNamedCompilerPhase` | became `NamedCompilerPhase` in 2.2 — *does not affect us*, the phase body is swapped reflectively |
| `KonanConfig` | became `NativeSecondStageCompilationConfig` in 2.4 |
| `KonanConfigKeys` | became `NativeConfigurationKeys` in 2.4, `OUTPUT` renamed `KONAN_OUTPUT_PATH` |
| `PhaseContext` | became `NativePhaseContext` in 2.4 |
| `LinkerPhaseInput` | gained `cacheInfo` and `extraLinkerFlags` in 2.5 — source compatible, but `copy$default` changed signature, so the 2.4 jar would throw `NoSuchMethodError` inside a 2.5 compiler |
| `CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY` | behind the error-level opt-in `org.jetbrains.kotlin.config.MessageCollectorAccess` in 2.5 (so is `CompilerConfiguration.messageCollector`). The marker does not exist earlier, so it is opted into from the build file of every project compiled against 2.5+, not in the shared sources |

`LINKER_ARGS`, `STATIC_FRAMEWORK` and `DEBUG_PREFIX_MAP` kept their names, so the typealias covers
them. `CompilerOutputKind` is deliberately not used: the framework is recognised from its output
path instead, which is one less internal API to track. SKIE keeps version-specific source sets under
`SKIE/kotlin-compiler/linker-plugin/src/` — consult them when bumping.

The compiler plugin needs `optIn` on
`org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi`, and its files carry
`@file:Suppress("invisible_reference", "invisible_member")` to reach the internal APIs.

## Conventions

- ktlint runs with `ktlint_official` style and experimental rules. Note the root ktlint filter is
  `include("**/kotlin/**")`, so `plugin-build/plugin` (under `src/main/java/`) is *not* checked while
  `plugin-build/compiler-plugin` is. Run `./gradlew reformatAll` before committing.
- Gradle task classes must stay `abstract` (Gradle instantiates them) — detekt 2.0 renamed the rule
  to `AbstractClassCanBeConcreteClass`, suppress it rather than refactoring.
- `kotlin.compiler.execution.strategy=in-process` is a deliberate workaround in both
  `gradle.properties` files for a `kotlin-compiler-embeddable` version clash on the buildscript
  classpath. Remove only once the real cause is found.

## Frameworks, static frameworks, XCFrameworks

Dynamic and static frameworks both go through the same path: the Swift object file is added to
`LinkerPhaseInput.objectFiles`, which Kotlin/Native passes to the linker or the archiver.

XCFrameworks need two extra things, both in `SwiftCodeBundlingConfigurator`:

- **Library evolution is forced** on any framework an XCFramework is assembled from. Detection
  matches `Framework.outputFile` against the input files of every `XCFrameworkTask` — over all of
  them, not only those in the task graph, so a framework is built identically whether it is linked
  on its own or through the XCFramework.
- **Fat frameworks are patched** by `MergeBundledSwiftIntoFatFramework`. `lipo` merges binaries
  only and the bundle structure comes from one input framework, so the `<triple>.swiftmodule` of the
  other architectures would be missing and Swift would refuse the import. Wired from
  `gradle.taskGraph.whenReady`, because a `FatFrameworkTask`'s frameworks are only known once KGP
  has finished configuring the XCFramework.

When checking an XCFramework, assert on `.swiftinterface` and not `.swiftmodule`: `xcodebuild
-create-xcframework` strips the binary Swift modules, which are tied to an exact compiler version,
and keeps the textual interfaces. Verify the merge itself on the fat framework under
`build/<name>XCFrameworkTemp/fatframework/`, before assembly.

## Incremental Swift compilation

Debug builds pass `-incremental -enable-batch-mode` with an output file map giving every source its
own `.o`, `.d`, `.swiftdeps` and `~partial.swiftmodule`; release builds use whole-module
optimisation with a single object declared on the map's root entry. All the resulting object files
go to the linker, and `deleteStaleIntermediates` removes the outputs of sources that disappeared.

Three constraints, each found the hard way with `-driver-show-incremental` (add it to
`freeSwiftCompilerArgs` to make the driver explain its decisions in `work/logs/swiftc.log`):

- **The root entry of the output file map must declare `swift-dependencies`.** The driver uses it as
  its build record path; without it, `Disabling incremental build: no build record path`.
- **Per-file entries must declare only outputs the compiler actually writes** — `object` and
  `swift-dependencies`. A `.d` without `-emit-dependencies`, or the `~partial.swiftmodule` modern
  Swift no longer emits, gives `Missing an output` and recompiles everything.
- **`deleteStaleIntermediates` strips only the last extension.** Unpacked sources are named
  `bundled.<origin>.<Source>`, so cutting at the first dot matches nothing and wipes every object
  file each build — which shows up as `Missing an output` too, from a completely different cause.

Incrementality also depends on timestamps, so two more things must stay as they are:

- `BundledSwiftUnpacking.unpack` writes with `writeBytesIfDifferent`, leaving unchanged sources
  untouched instead of rewriting them, and deletes the ones no klib provides any more.
- `prepareFrameworkForSwiftCompilation` copies the Kotlin header, apinotes and module map into the
  work directory only when their content differs. An unconditional copy moves their timestamps and
  makes the Swift compiler rebuild everything, every time.

Sources and output-file-map keys are the same relative paths, resolved against the working directory
(the unpacked sources directory); the source list is passed as a `@response` file.
