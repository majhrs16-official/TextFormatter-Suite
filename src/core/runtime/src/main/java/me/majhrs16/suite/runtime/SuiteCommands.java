package me.majhrs16.suite.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import me.majhrs16.suite.api.command.CommandArgument;
import me.majhrs16.suite.api.command.CommandContext;
import me.majhrs16.suite.api.command.CommandOption;
import me.majhrs16.suite.api.command.CommandRegistry;
import me.majhrs16.suite.api.command.CommandSpec;
import me.majhrs16.suite.api.runtime.ModuleState;
import me.majhrs16.suite.api.spi.PresetService;
import me.majhrs16.suite.manager.spi.InstallResult;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.RemoveResult;

/**
 * Built-in package commands registered in the neutral command tree.
 *
 * <p>They are ordinary {@link CommandSpec} nodes, exactly like module commands.
 * The platform adapter never sees this class; it only sees the root command
 * that delegates to {@link CommandRegistry}.</p>
 */
final class SuiteCommands {

    private static final String PERMISSION = "textformatter.suite.admin";

    private SuiteCommands() {
    }

    static void register(CommandRegistry commands, SuiteRuntime runtime) {
        commands.register(help(commands));
        commands.register(reload(runtime));
        commands.register(list(runtime));
        commands.register(state(runtime));
        commands.register(install(runtime));
        commands.register(remove(runtime));
        commands.register(upgrade(runtime));
        commands.register(repository(runtime));
        commands.register(cache(runtime));
        commands.register(presets(runtime));
    }

    private static CommandSpec help(CommandRegistry commands) {
        return CommandSpec.builder("help")
                .description("Muestra esta ayuda")
                .permission(PERMISSION)
                .handler(context -> {
                    context.reply("Uso: /" + context.root().display() + " <comando>");
                    for (CommandSpec command : commands.commands()) {
                        describe(context, "", command);
                    }
                })
                .build();
    }

    private static void describe(CommandContext context, String prefix, CommandSpec spec) {
        if (spec.permission() != null && !context.source().hasPermission(spec.permission())) {
            return;
        }
        String usage = spec.usage().isBlank() ? "" : " " + spec.usage();
        context.reply("  " + prefix + spec.name() + usage + "  " + spec.description());
        for (CommandOption option : spec.options()) {
            context.reply("    " + option.flagToken()
                    + (option.requiresValue() ? " <valor>" : "")
                    + "  " + option.description());
        }
        for (CommandSpec child : spec.children()) {
            describe(context, prefix + spec.name() + " ", child);
        }
    }

    private static CommandSpec reload(SuiteRuntime runtime) {
        return CommandSpec.builder("reload")
                .description("Recarga commands.yml y re-registra la raíz")
                .permission(PERMISSION)
                .handler(context -> {
                    CommandRootChange change = runtime.reloadCommandRoot();
                    context.reply(change.message());
                })
                .build();
    }

    private static CommandSpec list(SuiteRuntime runtime) {
        return CommandSpec.builder("list")
                .description("Lista los paquetes instalados")
                .permission(PERMISSION)
                .handler(context -> {
                    List<PackageEntry> packages = runtime.manager().packageList();
                    if (packages.isEmpty()) {
                        context.reply("No hay paquetes instalados.");
                        return;
                    }
                    Map<String, ModuleState> states = runtime.snapshot();
                    for (PackageEntry entry : packages) {
                        ModuleState state = states.get(entry.name());
                        context.reply(entry.name() + " " + entry.version()
                                + " [" + entry.channel() + "] " + entry.type()
                                + (state == null ? "" : " -> " + state));
                    }
                })
                .build();
    }

    private static CommandSpec state(SuiteRuntime runtime) {
        return CommandSpec.builder("state")
                .description("Muestra el estado runtime de los módulos")
                .permission(PERMISSION)
                .handler(context -> {
                    Map<String, ModuleState> states = runtime.snapshot();
                    if (states.isEmpty()) {
                        context.reply("No hay módulos conocidos.");
                        return;
                    }
                    states.forEach((id, state) -> context.reply(id + ": " + state));
                })
                .build();
    }

    private static CommandSpec install(SuiteRuntime runtime) {
        return CommandSpec.builder("install")
                .description("Instala y activa un ZIP local")
                .permission(PERMISSION)
                .usage("<zip>")
                .argument(CommandArgument.required("zip")
                        .describe("Ruta del ZIP, absoluta o relativa al data folder"))
                .handler(context -> {
                    Path zip = Path.of(context.requireArg(0));
                    if (!zip.isAbsolute()) {
                        zip = runtime.dataDir().resolve(zip);
                    }
                    List<PackageChange> results = runtime.installLocal(zip, false);
                    if (results.isEmpty()) {
                        context.reply("El paquete se instaló pero no contenía módulos activables.");
                        return;
                    }
                    for (PackageChange result : results) {
                        if (result.isSuccess()) {
                            context.reply(result.upgraded()
                                    ? "Actualizado: " + result.moduleId()
                                    : "Activado: " + result.moduleId());
                        } else {
                            context.reply("Instalado pero no activado: " + result.moduleId()
                                    + " (" + result.message() + ")");
                        }
                    }
                })
                .build();
    }

    private static CommandSpec remove(SuiteRuntime runtime) {
        return CommandSpec.builder("remove")
                .description("Desactiva y elimina un paquete")
                .permission(PERMISSION)
                .usage("<pkg> [version] [canal]")
                .argument(CommandArgument.required("pkg"))
                .argument(CommandArgument.optional("version"))
                .argument(CommandArgument.optional("canal"))
                .handler(context -> {
                    String name = context.requireArg(0);
                    String version = context.arg(1) == null ? "any" : context.arg(1);
                    String channel = context.arg(2) == null ? "stable" : context.arg(2);
                    runtime.removeLocal(name, version, channel, false);
                    context.reply("Eliminado: " + name);
                })
                .build();
    }

    private static CommandSpec upgrade(SuiteRuntime runtime) {
        return CommandSpec.builder("upgrade")
                .description("Actualiza todos los paquetes")
                .permission(PERMISSION)
                .handler(context -> reportInstall(context, runtime.upgrade()))
                .build();
    }

    private static CommandSpec repository(SuiteRuntime runtime) {
        return CommandSpec.builder("repo")
                .description("Operaciones contra repositorios")
                .permission(PERMISSION)
                .usage("<install|remove|upgrade>")
                .child(repoInstall(runtime))
                .child(repoRemove(runtime))
                .child(repoUpgrade(runtime))
                .build();
    }

    private static CommandSpec repoInstall(SuiteRuntime runtime) {
        return CommandSpec.builder("install")
                .description("Instala paquetes desde repositorios")
                .permission(PERMISSION)
                .usage("<pkg...>")
                .argument(CommandArgument.required("packages"))
                .handler(context -> {
                    List<String> names = new ArrayList<>(context.requireArgs(1));
                    reportInstall(context,
                            runtime.installFromRepositories(names, "*", "stable", false));
                })
                .build();
    }

    private static CommandSpec repoRemove(SuiteRuntime runtime) {
        return CommandSpec.builder("remove")
                .description("Elimina un paquete desde repositorios")
                .permission(PERMISSION)
                .usage("<pkg> [version] [canal]")
                .argument(CommandArgument.required("pkg"))
                .argument(CommandArgument.optional("version"))
                .argument(CommandArgument.optional("canal"))
                .handler(context -> {
                    String name = context.requireArg(0);
                    String version = context.arg(1) == null ? "any" : context.arg(1);
                    String channel = context.arg(2) == null ? "stable" : context.arg(2);
                    RemoveResult result =
                            runtime.removeFromRepositories(name, version, channel, false);
                    context.reply(result.success()
                            ? "Eliminado: " + result.packageName()
                            : "Error: " + result.error());
                })
                .build();
    }

    private static CommandSpec repoUpgrade(SuiteRuntime runtime) {
        return CommandSpec.builder("upgrade")
                .description("Actualiza paquetes desde repositorios")
                .permission(PERMISSION)
                .handler(context -> reportInstall(context, runtime.upgrade()))
                .build();
    }

    private static CommandSpec cache(SuiteRuntime runtime) {
        return CommandSpec.builder("cache")
                .description("Gestiona la caché de descargas")
                .permission(PERMISSION)
                .usage("<clean>")
                .child(CommandSpec.builder("clean")
                        .description("Borra descargas, parciales y manifiestos de operaciones")
                        .permission(PERMISSION)
                        .handler(context -> {
                            runtime.cacheClean();
                            context.reply("Caché de descargas limpiada.");
                        })
                        .build())
                .build();
    }

    private static CommandSpec presets(SuiteRuntime runtime) {
        return CommandSpec.builder("presets")
                .description("Lista y aplica presets de configuración")
                .permission(PERMISSION)
                .usage("<list|apply>")
                .child(presetList(runtime))
                .child(presetApply(runtime))
                .build();
    }

    private static CommandSpec presetList(SuiteRuntime runtime) {
        return CommandSpec.builder("list")
                .description("Lista los presets disponibles")
                .permission(PERMISSION)
                .handler(context -> {
                    PresetService service = runtime.services().find(PresetService.class)
                            .orElse(null);
                    if (service == null) {
                        context.reply("El paquete presets no está activo.");
                        return;
                    }
                    List<String> available = service.list();
                    context.reply(available.isEmpty()
                            ? "No hay presets disponibles."
                            : "Presets: " + String.join(", ", available));
                })
                .build();
    }

    private static CommandSpec presetApply(SuiteRuntime runtime) {
        return CommandSpec.builder("apply")
                .description("Aplica un preset y recarga los módulos activos")
                .permission(PERMISSION)
                .usage("<preset>")
                .argument(CommandArgument.required("preset")
                        .describe("Identificador del preset"))
                .handler(context -> {
                    PresetService service = runtime.services().find(PresetService.class)
                            .orElse(null);
                    if (service == null) {
                        context.reply("El paquete presets no está activo.");
                        return;
                    }
                    String presetId = context.requireArg(0);
                    List<ActivationResult> reloaded = new ArrayList<>();
                    boolean applied;
                    try {
                        applied = service.apply(presetId, runtime.dataDir(),
                                id -> reloaded.addAll(runtime.reloadActiveModules()));
                    } catch (RuntimeException failure) {
                        context.reply("Error al aplicar el preset " + presetId + ": "
                                + failure.getMessage());
                        return;
                    }
                    if (!applied) {
                        context.reply("Preset desconocido: " + presetId);
                        return;
                    }
                    List<String> failed = reloaded.stream()
                            .filter(result -> !result.isSuccess())
                            .map(result -> result.moduleId()
                                    + " (" + result.message() + ")")
                            .toList();
                    if (failed.isEmpty()) {
                        context.reply("Preset aplicado: " + presetId
                                + ". Módulos recargados.");
                    } else {
                        context.reply("Preset aplicado: " + presetId
                                + ". La recarga falló en: " + String.join(", ", failed)
                                + ". Revisa /state y reinicia si es necesario.");
                    }
                })
                .build();
    }

    private static void reportInstall(CommandContext context, InstallResult result) {
        if (result.requiresConfirmation()) {
            context.reply(result.confirmationMessage());
            return;
        }
        if (result.success()) {
            context.reply("Operación completada: " + result.packages());
            return;
        }
        context.reply("Error: " + result.error());
    }
}
