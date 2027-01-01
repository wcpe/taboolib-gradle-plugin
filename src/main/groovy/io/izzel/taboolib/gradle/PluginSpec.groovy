package io.izzel.taboolib.gradle

import io.izzel.taboolib.gradle.description.Dependencies
import io.izzel.taboolib.gradle.description.Description
import io.izzel.taboolib.gradle.description.Platforms
import org.gradle.api.model.ObjectFactory
import javax.inject.Inject
import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException

/** 新旧描述语法写入同一份声明。平台提供者依赖只在生成某一产物时追加。 */
class PluginSpec {
    private final Description target

    private final ObjectFactory objects

    @Inject
    PluginSpec(Description target, ObjectFactory objects) {
        this.target = target
        this.objects = objects
    }

    String getName() { target.name }
    void setName(String value) { target.name(value) }
    String getDescription() { target.spongeDesc }
    void setDescription(String value) { target.desc(value) }
    String getWebsite() { target.lin.links['homepage']?.url }
    void setWebsite(String value) { target.lin.name('homepage').url(value) }
    void authors(String... names) { for (String name : names) target.con.name(name) }

    void dependencies(Action<? super PluginDependencies> action) {
        action.execute(new PluginDependencies(target.dep, null))
    }

    void bukkit(Action<? super BukkitSpec> action) { action.execute(objects.newInstance(BukkitSpec, target)) }
    void nukkit(Action<? super NukkitSpec> action) { action.execute(objects.newInstance(NukkitSpec, target)) }
    void hytale(Action<? super HytaleSpec> action) { action.execute(objects.newInstance(HytaleSpec, target)) }
    void bungeeCord(Action<? super PlatformSpec> action) { platform(Platforms.BUNGEE, action) }
    void velocity(Action<? super PlatformSpec> action) { platform(Platforms.VELOCITY, action) }
    void afyBroker(Action<? super PlatformSpec> action) { platform(Platforms.AFYBROKER, action) }
    void sponge7(Action<? super PlatformSpec> action) { platform(Platforms.SPONGE7, action) }
    void sponge8(Action<? super PlatformSpec> action) { platform(Platforms.SPONGE8, action) }
    void cloudNetV3(Action<? super PlatformSpec> action) { platform(Platforms.CLOUDNETV3, action) }

    private void platform(Platforms type, Action<? super PlatformSpec> action) {
        action.execute(objects.newInstance(PlatformSpec, target, type))
    }

    static class PlatformSpec {
        protected final Description target
        private final Platforms type

        @Inject
        PlatformSpec(Description target, Platforms type) {
            this.target = target
            this.type = type
        }

        void dependencies(Action<? super PluginDependencies> action) {
            action.execute(new PluginDependencies(target.dep, type))
        }
    }

    static class BukkitSpec extends PlatformSpec {
        @Inject
        BukkitSpec(Description target) { super(target, Platforms.BUKKIT) }
        String getApiVersion() { target.bukkitNodes['api-version'] }
        void setApiVersion(String value) { target.bukkitApi(value) }
        String getPrefix() { target.bukkitNodes.prefix }
        void setPrefix(String value) { target.bukkitNodes.prefix = value }
        String getLoad() { target.bukkitNodes.load }
        void setLoad(String value) { target.bukkitNodes.load = value }
    }

    static class NukkitSpec extends PlatformSpec {
        @Inject
        NukkitSpec(Description target) { super(target, Platforms.NUKKIT) }
        String getApiVersion() { target.nukkitNodes.api }
        void setApiVersion(String value) { target.nukkitApi(value) }
        String getPrefix() { target.nukkitNodes.prefix }
        void setPrefix(String value) { target.nukkitNodes.prefix = value }
        String getLoad() { target.nukkitNodes.load }
        void setLoad(String value) { target.nukkitNodes.load = value }
    }

    static class HytaleSpec extends PlatformSpec {
        @Inject
        HytaleSpec(Description target) { super(target, Platforms.HYTALE) }
        String getGroup() { target.hytaleNodes.Group }
        void setGroup(String value) { target.hytaleGroup(value) }
        String getServerVersion() { target.hytaleNodes.ServerVersion }
        void setServerVersion(String value) { target.hytaleServerVersion(value) }
        boolean getDisabledByDefault() { target.hytaleNodes.DisabledByDefault ?: false }
        void setDisabledByDefault(boolean value) { target.hytaleDisabledByDefault(value) }
        boolean getIncludesAssetPack() { target.hytaleNodes.IncludesAssetPack ?: false }
        void setIncludesAssetPack(boolean value) { target.hytaleIncludesAssetPack(value) }
    }

    static class PluginDependencies {
        private final Dependencies target
        private final Platforms platform

        PluginDependencies(Dependencies target, Platforms platform) {
            this.target = target
            this.platform = platform
        }

        void required(String... names) { names.each { add(it) } }
        void optional(String... names) { names.each { add(it).optional(true) } }
        void loadBefore(String... names) { names.each { add(it).loadbefore(true) } }

        private Dependencies.Dependency add(String name) {
            if (!name?.trim()) throw new InvalidUserDataException('[TabooLib] 插件依赖名不能为空')
            def dependency = target.name(name)
            if (platform != null) dependency.with(platform.key)
            return dependency
        }
    }
}
