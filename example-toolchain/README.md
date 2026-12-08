# Swift code bundling under the Kotlin Toolchain

The counterpart of [`example/`](../example), for the [Kotlin Toolchain](https://kotlin-toolchain.org)
instead of Gradle. Two modules, the smallest shape the feature needs:

- **`shared`** — a `lib` with Kotlin and Swift in the same source directories. Its klib is where the
  Swift is written.
- **`app`** — the `ios/app` the framework is built for. The toolchain links one
  `KotlinModules.framework` out of this module and everything it depends on, and that is where the
  Swift is compiled into the framework.

There is no Gradle plugin here, and nothing to install beyond the compiler plugin named in both
`module.yaml` files: all four steps of the feature happen inside the Kotlin/Native compiler, which
the toolchain hands the plugin by Maven coordinates.

## Running it

With the Kotlin Toolchain CLI and Xcode at hand:

```bash
kotlin build                 # the app, Xcode included
kotlin show tasks            # the framework task, if you want that alone
```

This example deliberately carries no `./kotlin` wrapper: a wrapper pins a CLI version and its
checksum, which would go stale here. `:plugin:toolchainTest` writes one of its own and builds this
very project, so it is checked on every run of that lot.

The framework, once built:

```bash
F=$(find build -name KotlinModules.framework | head -1)
nm -gU "$F/KotlinModules" | grep SwiftGreeter
ls "$F/Modules/KotlinModules.swiftmodule"
grep "module KotlinModules.Swift" "$F/Modules/module.modulemap"
```

## Two things to copy along with the YAML

- **Declare the compiler plugin in every module it should act on** — in each library that carries
  Swift, so the Swift travels in that module's klib, and in the `ios/app`, where the framework is
  linked. The toolchain has no project-wide way to apply a compiler plugin.
- **Name the build that matches your Kotlin version** — `compiler-plugin-kotlin-2.4` for Kotlin
  2.4.x. The builds are not interchangeable; get it wrong and the build says which one you want.
