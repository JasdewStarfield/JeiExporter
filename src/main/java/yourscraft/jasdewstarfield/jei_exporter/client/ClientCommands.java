package yourscraft.jasdewstarfield.jei_exporter.client;

import com.mojang.brigadier.CommandDispatcher;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import yourscraft.jasdewstarfield.jei_exporter.JeiExporter;

@Mod.EventBusSubscriber(modid = JeiExporter.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ClientCommands {
    private ClientCommands() {
    }

    @SubscribeEvent
    public static void registerClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("jeiexporter")
                .then(Commands.literal("export")
                        .executes(context -> export(context.getSource()))));
    }

    private static int export(CommandSourceStack source) {
        return JeiRuntimeHolder.getRuntime()
                .map(runtime -> runExport(source, runtime))
                .orElseGet(() -> {
                    source.sendFailure(Component.literal(
                            "JEI runtime is not ready yet. Open a world or wait for JEI to finish loading."));
                    return 0;
                });
    }

    private static int runExport(CommandSourceStack source, mezz.jei.api.runtime.IJeiRuntime runtime) {
        Path outputDirectory = resolveOutputDirectory();
        source.sendSuccess(() -> Component.literal("Exporting JEI recipes to " + outputDirectory), false);
        try {
            JeiExportService.ExportSummary summary =
                    new JeiExportService(runtime, JeiExporter.LOGGER).export(outputDirectory);
            source.sendSuccess(
                    () -> Component.literal("Exported "
                            + summary.recipeCount()
                            + " JEI recipes, "
                            + summary.ingredientCount()
                            + " ingredients, "
                            + summary.warningCount()
                            + " warnings."),
                    false);
            return summary.recipeCount();
        } catch (Exception exception) {
            JeiExporter.LOGGER.error("Failed to export JEI recipes", exception);
            source.sendFailure(Component.literal("Failed to export JEI recipes: " + exception.getMessage()));
            return 0;
        }
    }

    private static Path resolveOutputDirectory() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.gameDirectory.toPath()
                .resolve("jei-exporter")
                .resolve(resolveExportContextName(minecraft));
    }

    private static String resolveExportContextName(Minecraft minecraft) {
        MinecraftServer server = minecraft.getSingleplayerServer();
        if (server != null) {
            String levelName = server.getWorldData().getLevelName();
            if (!levelName.isBlank()) {
                return sanitizePathSegment(levelName);
            }
        }
        if (minecraft.level != null) {
            return sanitizePathSegment(minecraft.level.dimension().location().toString());
        }
        return "default";
    }

    private static String sanitizePathSegment(String value) {
        String sanitized = value.toLowerCase()
                .replace(':', '_')
                .replaceAll("[^a-z0-9._-]", "_")
                .replaceAll("_+", "_");
        if (sanitized.isBlank()) {
            return "default";
        }
        return sanitized;
    }
}
