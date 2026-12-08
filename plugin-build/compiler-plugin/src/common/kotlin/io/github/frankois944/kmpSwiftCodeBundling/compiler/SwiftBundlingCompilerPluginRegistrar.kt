@file:Suppress("invisible_reference", "invisible_member")

package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.jetbrains.kotlin.backend.konan.NativeGenerationState
import org.jetbrains.kotlin.backend.konan.driver.phases.CodegenPhase
import org.jetbrains.kotlin.backend.konan.driver.phases.LinkerPhase
import org.jetbrains.kotlin.backend.konan.driver.phases.LinkerPhaseInput
import org.jetbrains.kotlin.cli.common.config.kotlinSourceRoots
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration

/**
 * Entry point of the compiler plugin.
 *
 * The plugin does not touch the Kotlin frontend or IR: it wraps the Kotlin/Native `LinkerPhase` so
 * that the object file produced from the bundled Swift sources is handed to the native linker
 * together with the Kotlin ones, and - only when relative source paths are requested - the
 * `CodegenPhase`, to work around a Kotlin/Native bug described in [RelativeSourcePathsWorkaround].
 *
 * A compilation producing a klib instead gets [SwiftBundlingKlibStep], which puts the module's own
 * Swift inside that klib. Which of the two happens is decided by what the compiler is producing, not
 * by an option: the plugin is told nothing about the build it is running in.
 */
class SwiftBundlingCompilerPluginRegistrar : BaseSwiftBundlingRegistrar() {
    override val supportsK2: Boolean = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        if (!loadedIntoTheRightCompiler(configuration)) return

        val options =
            SwiftBundlingOptions(
                swiftVersion = configuration.get(SwiftBundlingConfigurationKeys.SWIFT_VERSION) ?: DEFAULT_SWIFT_VERSION,
                swiftLibraryEvolution =
                    configuration.get(SwiftBundlingConfigurationKeys.SWIFT_LIBRARY_EVOLUTION) ?: false,
                noClangModuleBreadcrumbsInStaticFrameworks =
                    configuration.get(SwiftBundlingConfigurationKeys.NO_CLANG_MODULE_BREADCRUMBS) ?: false,
                relativeSourcePathsInDebugSymbols =
                    configuration.get(SwiftBundlingConfigurationKeys.RELATIVE_SOURCE_PATHS) ?: false,
                freeCompilerArgs = configuration.get(SwiftBundlingConfigurationKeys.FREE_COMPILER_ARGS).orEmpty(),
            )

        registerSwiftBundlingIntoKlib(configuration)

        val linkerStep = SwiftBundlingLinkerStep(options)

        PhaseBodyInterception.install(
            phase = LinkerPhase,
            keyName = LINKER_PHASE_INTERCEPTOR_KEY,
            configuration = configuration,
            configurationOf = { (it as PhaseContext).config.configuration },
        ) { context, input, next ->
            linkerStep.run(context as PhaseContext, input as LinkerPhaseInput) { nextContext, nextInput ->
                next(nextContext, nextInput)
            }
        }

        if (options.relativeSourcePathsInDebugSymbols) {
            PhaseBodyInterception.install(
                phase = CodegenPhase,
                keyName = CODEGEN_PHASE_INTERCEPTOR_KEY,
                configuration = configuration,
                configurationOf = { (it as NativeGenerationState).config.configuration },
            ) { context, input, next ->
                RelativeSourcePathsWorkaround.apply(context as NativeGenerationState)
                next(context, input)
            }
        }
    }

    /**
     * Reports what [CompilerVersionGuard] has to say, and answers whether to go on.
     *
     * Nothing is registered when the jar is the wrong one for this compiler: the error fails the
     * compilation anyway, and a plugin that goes on to wrap a phase it was not built against would
     * bury that message under a `NoSuchMethodError`.
     */
    private fun loadedIntoTheRightCompiler(configuration: CompilerConfiguration): Boolean {
        val verdict = CompilerVersionGuard.verdict()
        val severity =
            when (verdict.severity) {
                CompilerVersionGuard.Severity.NONE -> null
                CompilerVersionGuard.Severity.WARNING -> CompilerMessageSeverity.WARNING
                CompilerVersionGuard.Severity.ERROR -> CompilerMessageSeverity.ERROR
            }
        if (severity != null) {
            configuration
                .get(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY)
                ?.report(severity, verdict.message)
        }
        return verdict.severity != CompilerVersionGuard.Severity.ERROR
    }

    /**
     * Bundles the module's Swift into the klib this compilation produces, at the end of it.
     *
     * The klib is the compiler's own output, so there is no later moment to write into it from -
     * hence a disposable, which the compiler runs when the compilation is disposed of. It runs after
     * a failed compilation too, and writing into the klib of a failed build would leave a stale
     * source inside it, so the message collector is asked first.
     */
    private fun ExtensionStorage.registerSwiftBundlingIntoKlib(configuration: CompilerConfiguration) {
        val step = swiftBundlingIntoKlib(configuration) ?: return

        registerDisposable(
            object : CompilerPluginRegistrar.PluginDisposable {
                override fun dispose() {
                    val failed =
                        configuration.get(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY)?.hasErrors() == true

                    if (!failed) {
                        step.run()
                    }
                }
            },
        )
    }

    /**
     * The step to run at the end of this compilation, or null when there is nothing to do: it is
     * producing something other than a klib, or has no Swift beside its Kotlin.
     *
     * Swift this plugin refuses is reported here rather than from the disposable, while the
     * compilation can still fail properly on it.
     */
    private fun swiftBundlingIntoKlib(configuration: CompilerConfiguration): SwiftBundlingKlibStep? {
        val outputPath =
            configuration
                .get(outputPathKey)
                ?.takeUnless { it.endsWith(FrameworkLayout.FRAMEWORK_SUFFIX) }
                ?: return null

        val sources = BundledSwiftSources.discover(configuration.kotlinSourceRoots.map { it.path })
        val duplicates = BundledSwiftSources.duplicateNames(sources)

        return when {
            sources.isEmpty() -> null
            duplicates.isNotEmpty() -> {
                configuration.get(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY)?.report(
                    CompilerMessageSeverity.ERROR,
                    duplicates.entries.joinToString(
                        prefix = DUPLICATE_SOURCES_MESSAGE,
                        separator = "",
                    ) { (name, files) ->
                        "\n  $name: " + files.joinToString { it.absolutePath }
                    },
                )

                null
            }
            else -> SwiftBundlingKlibStep(sources, outputPath)
        }
    }

    private companion object {
        const val DEFAULT_SWIFT_VERSION = "5"
        const val LINKER_PHASE_INTERCEPTOR_KEY = "kmpSwiftCodeBundling.linkerPhaseInterceptor"
        const val CODEGEN_PHASE_INTERCEPTOR_KEY = "kmpSwiftCodeBundling.codegenPhaseInterceptor"
        const val DUPLICATE_SOURCES_MESSAGE =
            "Swift requires every file of a module to have a unique name, whatever its directory. " +
                "These bundled Swift sources share a name:"
    }
}
