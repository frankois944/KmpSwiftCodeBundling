# KMP Swift Code Bundling

Write Swift next to your Kotlin, get **one framework** with both inside.

[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.github.frankois944.kmpSwiftCodeBundling?label=Gradle%20Plugin%20Portal&color=02303A)](https://plugins.gradle.org/plugin/io.github.frankois944.kmpSwiftCodeBundling)
[![Build](https://github.com/frankois944/KmpSwiftCodeBundling/actions/workflows/pre-merge.yaml/badge.svg)](https://github.com/frankois944/KmpSwiftCodeBundling/actions/workflows/pre-merge.yaml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2%2B-7F52FF?logo=kotlin&logoColor=white)
![Platforms](https://img.shields.io/badge/platforms-iOS%20%7C%20macOS%20%7C%20watchOS%20%7C%20tvOS-lightgrey)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

Kotlin Multiplatform gives your Apple targets a framework full of Kotlin, and the moment you need
real Swift in it you normally end up shipping a second module, with its own build, its own
versioning and a bridge in between. This plugin — a standalone reimplementation of
[SKIE's Swift code bundling](https://skie.touchlab.co/features/swift-code-bundling) — compiles your
Swift into the *same* framework the Kotlin compiler produces, as a Swift overlay of its module: one
binary, one `import`, one version.

```swift
import ExampleKit

Greeting().greet(name: "François")   // Kotlin
Greeter.greet("François")            // your Swift
```

> **Note:** [SKIE already supports Swift bundling](https://skie.touchlab.co/features/swift-code-bundling).
> If you already use SKIE, you get this feature there — this plugin is a standalone alternative for
> projects that don't.

## Quick start

### With Gradle

**1.** Apply the plugin next to `kotlin("multiplatform")`:

```kotlin
plugins {
    kotlin("multiplatform")
    id("io.github.frankois944.kmpSwiftCodeBundling") version "0.3.0"
}
```

**2.** Put Swift files in a `swift` directory beside the `kotlin` one, in the same source set:

```
src/
  commonMain/
    kotlin/Greeting.kt
    swift/Greeter.swift        ← every Apple target
  iosMain/
    kotlin/IosThing.kt
    swift/DeviceInfo.swift     ← iOS targets only
```

**3.** Build the way you already do — `linkDebugFrameworkIosArm64`,
`embedAndSignAppleFrameworkForXcode`, `assembleXCFramework`. The Swift comes along.

### With the Kotlin Toolchain

The [Kotlin Toolchain](https://kotlin-toolchain.org) runs no Gradle plugin, but it does load a Kotlin
compiler plugin by Maven coordinates — and the compiler plugin *is* the engine of this feature, so
there is nothing else to install. In `module.yaml`:

```yaml
settings:
  kotlin:
    compilerPlugins:
      - id: io.github.frankois944.kmpSwiftCodeBundling
        dependency: io.github.frankois944.kmpSwiftCodeBundling:compiler-plugin-kotlin-2.5:0.3.0
        options:
          swiftVersion: "5"
          swiftLibraryEvolution: "true"
```

The compiler plugin jars live on Maven Central, from 0.3.0 on; the whole pipeline runs inside the
compiler, so there is no build-tool support to add beyond `-Xplugin=`, which the Toolchain does for
you. What the Toolchain cannot do yet is documented in
[docs/kotlin-toolchain-adaptation.md](docs/kotlin-toolchain-adaptation.md).

Pick the artifact that matches the Kotlin version you build with — `compiler-plugin-kotlin-2.5` for
Kotlin 2.5.x, and so on down the table under [Kotlin versions](#kotlin-versions). Gradle picks it for
you; here you name it, and picking the wrong one is reported as such — the plugin knows which Kotlin
it was built for and says which artifact you want. The `options:` are the same ones the `swiftCodeBundling { }` block sets, by
their [configuration](#configuration) names — `freeSwiftCompilerArgs` excepted, which takes a single
argument there, `options:` being a plain map.

The Swift goes **beside the Kotlin**, in the platform-qualified directory it belongs to — `src/` for
every target, `src@ios/` for the iOS ones. There is no `swift` directory to declare: the compiler
plugin looks for `*.swift` in the source directories it is compiling, writes them into the klib
itself, and reads them back out of every klib at link time.

Two consequences worth knowing, both of them the same rule seen from two sides:

- **A directory holding Swift but no Kotlin is invisible to the plugin** — the compiler is handed
  source *files*, and a module with no Kotlin at all is not compiled. One `.kt` file in the directory
  is enough.
- **Declare the plugin in every module it should act on**: in each `kmp/lib` that carries Swift, so
  it travels in that module's klib, and in the `ios/app`, where the framework is linked. The
  toolchain has no project-wide way to apply a compiler plugin.

And the trap that follows: an `ios/app` module must hold its entry point in `src/main.swift`, which
is Xcode's to compile. It is left alone only because that module has no Kotlin — put a `.kt` file
beside it and the entry point gets bundled into the framework as well.

## Writing the Swift

```swift
public enum Greeter {
    public static func greet(_ name: String) -> String {
        Greeting().greet(name: name)   // a Kotlin class from this module
    }
}
```

Three rules, and the build tells you when you break the third:

- **Mark everything you expose as `public`.** Swift defaults to `internal`, unlike Kotlin — anything
  without a modifier is invisible outside the framework. This is the one that bites first.
- **Add `@objc`** to whatever Objective-C consumers need to see. Swift-only consumers do not need it.
- **File names must be unique** across all your source sets, whatever the directory — Swift requires
  it of every file in a module.

### Where the files go

`src/<sourceSet>/kotlin` → `src/<sourceSet>/swift`, for **every** source set of the compilation. The
Swift travels exactly as far as the Kotlin next to it:

| Directory | Reaches |
| --- | --- |
| `src/commonMain/swift` | every Apple framework of the module |
| `src/appleMain/swift`, `src/iosMain/swift` | the frameworks under that part of the hierarchy |
| `src/iosArm64Main/swift` | the `iosArm64` framework only |
| `src/macosArm64Main/swift` | the `macosArm64` framework only |

Intermediate source sets you declared yourself follow the same rule, and so do compilations other
than `main`. It is the layout [SKIE](https://skie.touchlab.co/features/swift-code-bundling) uses, so
moving from it changes nothing on disk.

### Swift from the modules you depend on

Your Swift travels **inside the klib**, so it reaches whoever links that klib. A module that depends
on yours — in the same build or resolved from a repository — gets your Swift compiled into its own
framework, and so does an app that links several such modules. Nothing to declare on either side:
publish the module the way you already do.

## Configuration

All optional; the defaults suit local development.

```kotlin
swiftCodeBundling {
    enabled.set(true)                                       // false turns bundling off entirely
    swiftVersion.set("5")                                   // -swift-version
    freeSwiftCompilerArgs.set(listOf("-warnings-as-errors"))
}
```

### Shipping a framework someone else compiles against

Publishing an XCFramework, or a framework another team builds against? Turn on the three options
that make it portable:

```kotlin
swiftCodeBundling {
    produceDistributableFramework()
}
```

| Option | What it does |
| --- | --- |
| `enableSwiftLibraryEvolution` | Stable ABI and `.swiftinterface` files. Slower to build; enabled automatically inside an XCFramework. |
| `noClangModuleBreadcrumbsInStaticFrameworks` | Keeps build-machine module cache paths out of static framework binaries. |
| `enableRelativeSourcePathsInDebugSymbols` | Relative source paths, so Kotlin *and* Swift stay debuggable from another checkout. |

Each can also be set on its own. They mirror
[SKIE's Swift compiler options](https://skie.touchlab.co/configuration/swift-compiler).

## Kotlin versions

The plugin runs inside the Kotlin/Native compiler, so a build of it is tied to a Kotlin version. It
ships one compiler artifact per version and picks the right one from your build — nothing to
configure. Kotlin releases newer than those listed fall back to the most recent variant.

| Kotlin | Built against |
| --- | --- |
| 2.2.x | 2.2.21 |
| 2.3.x | 2.3.21 |
| 2.4.x | 2.4.10 |
| 2.5.x and newer | 2.5.0 |

## When the Swift does not compile

swiftc runs inside the link task, so its errors come out with that task's output. The command line it
was given and everything it printed are kept beside the framework:

```
build/bin/<target>/swift-code-bundling/<binary>/logs/swiftc.log
```

Anything you add to `freeSwiftCompilerArgs` — `-driver-show-incremental` to have the compiler explain
what it rebuilds, say — shows up in that log.

## Known limitations

- **Cannot run alongside [SKIE](https://skie.touchlab.co).** SKIE bundles Swift code the same way,
  by intercepting the same Kotlin/Native linker phase. When SKIE is applied to the same module this
  plugin disables itself and logs a warning, leaving the framework to SKIE — use SKIE's own Swift
  code bundling there, or remove SKIE.

## Contributing

See [CLAUDE.md](CLAUDE.md) for the architecture, the build commands and the pitfalls.

## License

[MIT](LICENSE). Reimplements a feature of [SKIE](https://github.com/touchlab/SKIE), Copyright 2023
Touchlab, Inc., Apache License 2.0 — see [NOTICE](NOTICE) and
[licenses/](licenses/LICENSE-Apache-2.0.txt). Not affiliated with or endorsed by Touchlab.
