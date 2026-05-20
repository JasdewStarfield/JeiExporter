package yourscraft.jasdewstarfield.jei_exporter.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

public final class JeiExportService {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final IJeiRuntime runtime;
    private final IRecipeManager recipeManager;
    private final IIngredientManager ingredientManager;
    private final Logger logger;
    private final Map<String, List<String>> indexByInput = new LinkedHashMap<>();
    private final Map<String, List<String>> indexByOutput = new LinkedHashMap<>();
    private final Map<String, List<String>> indexByCategory = new LinkedHashMap<>();
    private final Set<String> seenIngredientUids = new LinkedHashSet<>();
    private final Set<String> seenRecipeIds = new LinkedHashSet<>();
    private int recipeCount;
    private int warningCount;

    public JeiExportService(IJeiRuntime runtime, Logger logger) {
        this.runtime = runtime;
        this.recipeManager = runtime.getRecipeManager();
        this.ingredientManager = runtime.getIngredientManager();
        this.logger = logger;
    }

    public ExportSummary export(Path outputDirectory) throws IOException {
        Files.createDirectories(outputDirectory);

        Path recipesPath = outputDirectory.resolve("recipes.jsonl");
        Path ingredientsPath = outputDirectory.resolve("ingredients.jsonl");
        Path recipesTemp = outputDirectory.resolve("recipes.jsonl.tmp");
        Path ingredientsTemp = outputDirectory.resolve("ingredients.jsonl.tmp");

        Files.deleteIfExists(recipesTemp);
        Files.deleteIfExists(ingredientsTemp);

        try (BufferedWriter recipeWriter = Files.newBufferedWriter(recipesTemp, StandardCharsets.UTF_8);
                BufferedWriter ingredientWriter = Files.newBufferedWriter(ingredientsTemp, StandardCharsets.UTF_8)) {
            exportRecipes(recipeWriter, ingredientWriter);
        }

        replaceFile(recipesTemp, recipesPath);
        replaceFile(ingredientsTemp, ingredientsPath);
        writeJson(outputDirectory.resolve("index_by_input.json"), indexByInput);
        writeJson(outputDirectory.resolve("index_by_output.json"), indexByOutput);
        writeJson(outputDirectory.resolve("index_by_category.json"), indexByCategory);

        return new ExportSummary(recipeCount, seenIngredientUids.size(), warningCount);
    }

    private void exportRecipes(BufferedWriter recipeWriter, BufferedWriter ingredientWriter) throws IOException {
        List<IRecipeCategory<?>> categories = recipeManager.createRecipeCategoryLookup()
                .includeHidden()
                .get()
                .toList();

        for (IRecipeCategory<?> category : categories) {
            exportCategory(category, recipeWriter, ingredientWriter);
        }
    }

    private <T> void exportCategory(
            IRecipeCategory<T> category, BufferedWriter recipeWriter, BufferedWriter ingredientWriter)
            throws IOException {
        RecipeType<T> recipeType = category.getRecipeType();
        String categoryUid = recipeType.getUid().toString();
        String title = category.getTitle().getString();
        List<T> recipes = recipeManager.createRecipeLookup(recipeType)
                .includeHidden()
                .get()
                .toList();

        for (T recipe : recipes) {
            String recipeId = createRecipeId(category, recipe, categoryUid);
            JsonObject recipeJson = createBaseRecipeJson(recipeId, categoryUid, title, recipe);
            addToIndex(indexByCategory, categoryUid, recipeId);

            Optional<IRecipeLayoutDrawable<T>> layout = createRecipeLayout(category, recipe, recipeId);
            if (layout.isPresent()) {
                addSlots(recipeJson, layout.get().getRecipeSlotsView(), ingredientWriter, recipeId);
            } else {
                recipeJson.add("inputs", new JsonArray());
                recipeJson.add("outputs", new JsonArray());
                recipeJson.add("catalysts", new JsonArray());
                recipeJson.add("renderOnly", new JsonArray());
            }

            recipeWriter.write(GSON.toJson(recipeJson));
            recipeWriter.newLine();
            recipeCount++;
        }
    }

    private <T> JsonObject createBaseRecipeJson(String recipeId, String categoryUid, String title, T recipe) {
        JsonObject recipeJson = new JsonObject();
        recipeJson.addProperty("id", recipeId);
        recipeJson.addProperty("category", categoryUid);
        recipeJson.addProperty("title", title);
        recipeJson.addProperty("rawRecipeClass", recipe.getClass().getName());
        return recipeJson;
    }

    private <T> Optional<IRecipeLayoutDrawable<T>> createRecipeLayout(
            IRecipeCategory<T> category, T recipe, String recipeId) {
        try {
            return recipeManager.createRecipeLayoutDrawable(
                    category,
                    recipe,
                    runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup());
        } catch (RuntimeException exception) {
            warningCount++;
            logger.warn("Could not create JEI recipe layout for {}", recipeId, exception);
            return Optional.empty();
        }
    }

    private void addSlots(
            JsonObject recipeJson, IRecipeSlotsView slotsView, BufferedWriter ingredientWriter, String recipeId)
            throws IOException {
        Map<RecipeIngredientRole, JsonArray> slotsByRole = new EnumMap<>(RecipeIngredientRole.class);
        slotsByRole.put(RecipeIngredientRole.INPUT, new JsonArray());
        slotsByRole.put(RecipeIngredientRole.OUTPUT, new JsonArray());
        slotsByRole.put(RecipeIngredientRole.CATALYST, new JsonArray());
        slotsByRole.put(RecipeIngredientRole.RENDER_ONLY, new JsonArray());

        for (IRecipeSlotView slotView : slotsView.getSlotViews()) {
            RecipeIngredientRole role = slotView.getRole();
            JsonArray roleSlots = slotsByRole.get(role);
            if (roleSlots == null) {
                continue;
            }

            JsonObject slotJson = new JsonObject();
            slotView.getSlotName().ifPresent(slotName -> slotJson.addProperty("name", slotName));
            JsonArray ingredientsJson = new JsonArray();
            List<ITypedIngredient<?>> typedIngredients = slotView.getAllIngredients().toList();
            for (ITypedIngredient<?> typedIngredient : typedIngredients) {
                JsonObject ingredientJson = serializeIngredient(typedIngredient);
                ingredientsJson.add(ingredientJson);
                String uid = ingredientJson.get("uid").getAsString();
                writeIngredientIfNew(uid, ingredientJson, ingredientWriter);

                if (role == RecipeIngredientRole.INPUT) {
                    addToIndex(indexByInput, uid, recipeId);
                } else if (role == RecipeIngredientRole.OUTPUT) {
                    addToIndex(indexByOutput, uid, recipeId);
                }
            }

            slotJson.add("ingredients", ingredientsJson);
            roleSlots.add(slotJson);
        }

        recipeJson.add("inputs", slotsByRole.get(RecipeIngredientRole.INPUT));
        recipeJson.add("outputs", slotsByRole.get(RecipeIngredientRole.OUTPUT));
        recipeJson.add("catalysts", slotsByRole.get(RecipeIngredientRole.CATALYST));
        recipeJson.add("renderOnly", slotsByRole.get(RecipeIngredientRole.RENDER_ONLY));
    }

    private void writeIngredientIfNew(String uid, JsonObject ingredientJson, BufferedWriter ingredientWriter)
            throws IOException {
        if (seenIngredientUids.add(uid)) {
            ingredientWriter.write(GSON.toJson(ingredientJson));
            ingredientWriter.newLine();
        }
    }

    private <T> JsonObject serializeIngredient(ITypedIngredient<T> typedIngredient) {
        T ingredient = typedIngredient.getIngredient();
        IIngredientType<T> ingredientType = typedIngredient.getType();
        IIngredientHelper<T> helper = ingredientManager.getIngredientHelper(ingredientType);

        JsonObject ingredientJson = new JsonObject();
        String uid = safeString(
                () -> helper.getUniqueId(ingredient, UidContext.Recipe),
                ingredientType.getUid() + ":" + stableHash(String.valueOf(ingredient)));
        ingredientJson.addProperty("uid", uid);
        ingredientJson.addProperty("type", ingredientType.getUid());
        addStringIfPresent(ingredientJson, "resourceLocation", safeResourceLocation(() -> helper.getResourceLocation(ingredient)));
        addStringIfPresent(ingredientJson, "displayName", safeString(() -> helper.getDisplayName(ingredient), null));
        addStringIfPresent(ingredientJson, "modId", safeString(() -> helper.getDisplayModId(ingredient), null));
        ingredientJson.addProperty("count", safeLong(() -> helper.getAmount(ingredient), 1L));

        Optional<ItemStack> itemStack = typedIngredient.getItemStack();
        itemStack.ifPresent(stack -> addItemStackFields(ingredientJson, stack));

        return ingredientJson;
    }

    private void addItemStackFields(JsonObject ingredientJson, ItemStack itemStack) {
        ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(itemStack.getItem());
        if (itemId != null) {
            ingredientJson.addProperty("resourceLocation", itemId.toString());
        }
        ingredientJson.addProperty("count", itemStack.getCount());
        CompoundTag tag = itemStack.getTag();
        if (tag != null && !tag.isEmpty()) {
            ingredientJson.addProperty("nbt", tag.toString());
        }
    }

    private <T> String createRecipeId(IRecipeCategory<T> category, T recipe, String categoryUid) {
        ResourceLocation registryName = safeResourceLocation(() -> category.getRegistryName(recipe));
        String baseId = registryName != null
                ? registryName.toString()
                : categoryUid + "/" + stableHash(recipe.getClass().getName() + ":" + Objects.toString(recipe));

        if (seenRecipeIds.add(baseId)) {
            return baseId;
        }

        int suffix = 2;
        String candidate = baseId + "#" + suffix;
        while (!seenRecipeIds.add(candidate)) {
            suffix++;
            candidate = baseId + "#" + suffix;
        }
        return candidate;
    }

    private void writeJson(Path path, Map<String, List<String>> value) throws IOException {
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.deleteIfExists(temp);
        try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            GSON.toJson(value, writer);
        }
        replaceFile(temp, path);
    }

    private static void addToIndex(Map<String, List<String>> index, String key, String recipeId) {
        List<String> recipeIds = index.computeIfAbsent(key, ignored -> new java.util.ArrayList<>());
        if (!recipeIds.contains(recipeId)) {
            recipeIds.add(recipeId);
        }
    }

    private static void replaceFile(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void addStringIfPresent(JsonObject jsonObject, String property, ResourceLocation value) {
        if (value != null) {
            jsonObject.addProperty(property, value.toString());
        }
    }

    private static void addStringIfPresent(JsonObject jsonObject, String property, String value) {
        if (value != null && !value.isBlank()) {
            jsonObject.addProperty(property, value);
        }
    }

    private static ResourceLocation safeResourceLocation(Supplier<ResourceLocation> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static String safeString(Supplier<String> supplier, String fallback) {
        try {
            String value = supplier.get();
            return value == null ? fallback : value;
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static long safeLong(Supplier<Long> supplier, long fallback) {
        try {
            return supplier.get();
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static String stableHash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (int index = 0; index < Math.min(bytes.length, 8); index++) {
                builder.append(String.format("%02x", bytes[index]));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException exception) {
            return Integer.toHexString(value.hashCode());
        }
    }

    public record ExportSummary(int recipeCount, int ingredientCount, int warningCount) {
    }
}
