package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.data.danmaku.danmakuModule
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.playerBackendSettingsModule
import me.paxton.yanamix.data.player.playerCacheSettingsModule
import me.paxton.yanamix.data.player.playerEngineSettingsModule
import me.paxton.yanamix.data.player.playerInteractionModule
import me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule
import me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import org.koin.compose.KoinContext
import org.koin.core.KoinApplication
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.instance.FactoryInstanceFactory
import org.koin.core.instance.InstanceFactory
import org.koin.core.instance.ScopedInstanceFactory
import org.koin.core.instance.SingleInstanceFactory
import org.koin.core.module.Module
import org.koin.dsl.module

/** The platform entry owns this container. No Activity or composition belongs in its modules. */
fun createYanamixApplication(
    platformModule: Module = platformFakeModule,
    datasourceModule: Module? = null,
    playerBackendModule: Module = fakePlayerBackendModule,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
): KoinApplication {
    val definitions = listOfNotNull(
        if (datasourceModule != null) dataRealServerModule else dataFakeModule,
        platformModule,
        playerBackendModule,
        datasourceModule,
        danmakuModule,
        playerInteractionModule,
        playerBackendSettingsModule,
        playerEngineSettingsModule,
        // Mobile has a bounded application heap; retain the existing platform-specific profiles.
        playerCacheSettingsModule(if (uiFormFactor == UiFormFactor.Desktop) PlayerCacheOptions.Desktop else PlayerCacheOptions.Mobile),
        dandanplayModule,
        dandanplayCompatibleModule,
    )
    val application = KoinApplication.init()
    try {
        application.modules(isolateModuleInstances(definitions))
        application.createEagerInstances()
        return application
    } catch (failure: Throwable) {
        try {
            application.close()
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }
}

/**
 * Koin 4.0.3 stores singleton values in Module's InstanceFactory, rather than in each Koin.
 * Copy the factory cache for independent previews and application owners. Keep the definition
 * (including onClose), alias keys, declared scoped bindings, includes and eager membership.
 */
@OptIn(KoinInternalApi::class)
private fun isolateModuleInstances(modules: List<Module>): List<Module> {
    val copies = mutableMapOf<Module, Module>()
    val factories = mutableMapOf<InstanceFactory<*>, InstanceFactory<*>>()
    fun copyFactory(original: InstanceFactory<*>): InstanceFactory<*> = factories.getOrPut(original) {
        when (original) {
            is SingleInstanceFactory<*> -> SingleInstanceFactory(original.beanDefinition)
            is FactoryInstanceFactory<*> -> FactoryInstanceFactory(original.beanDefinition)
            is ScopedInstanceFactory<*> -> ScopedInstanceFactory(original.beanDefinition, original.holdInstance)
            else -> error("Unsupported Koin instance factory: $original")
        }
    }
    fun copyModule(original: Module): Module {
        copies[original]?.let { return it }
        val copy = module {}
        copies[original] = copy
        original.mappings.forEach { (key, factory) ->
            copy.mappings[key] = copyFactory(factory)
            if (factory is ScopedInstanceFactory<*>) {
                copy.scope(factory.beanDefinition.scopeQualifier) {}
            }
        }
        original.eagerInstances.forEach { factory ->
            copy.prepareForCreationAtStart(copyFactory(factory) as SingleInstanceFactory<*>)
        }
        copy.includes(original.includedModules.map(::copyModule))
        return copy
    }
    return modules.map(::copyModule)
}

private class CompositionApplication(val application: KoinApplication) : RememberObserver {
    override fun onRemembered() = Unit
    override fun onForgotten() = application.close()
    override fun onAbandoned() = application.close()
}

/** Standalone previews/tests own a remembered container; platform Applications retain theirs. */
@Composable
internal fun YanamixApplicationContext(
    application: KoinApplication?,
    createApplication: () -> KoinApplication,
    content: @Composable () -> Unit,
) {
    val selected = application ?: remember { CompositionApplication(createApplication()) }.application
    KoinContext(context = selected.koin, content = content)
}
