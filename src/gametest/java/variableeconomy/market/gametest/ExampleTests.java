package variableeconomy.market.gametest;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static variableeconomy.market.gametest.CoreTestSupport.*;

/**
 * The example configurations in {@code docs/examples/} (copied into the GameTests' resources by the build) load
 * without a single problem: every catalog file through the real catalog loader, every class through the class loader,
 * and every server-config excerpt against the server config's own checks.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExampleTests {
    private ExampleTests() {
    }

    private static Path examples() {
        return ModList.get().getModFileById(MarketModule.MOD_ID).getFile().findResource("variable_economy_market_tests", "examples");
    }

    private static List<Path> files(String folder, String extension) {
        try (var paths = Files.list(examples().resolve(folder))) {
            return paths.filter(p -> p.toString().endsWith(extension)).sorted().toList();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String name(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.lastIndexOf('.'));
    }

    @GameTest(template = EMPTY)
    public static void theExampleCatalogFilesLoadCleanly(GameTestHelper helper) {
        List<Path> catalog = files("catalog/market", ".json");
        helper.assertTrue(catalog.size() >= 3, "the example catalog files are there: " + catalog);
        for (Path file : catalog) {
            JsonElement json = JsonParser.parseString(read(file));
            MarketCatalog.Loaded loaded = MarketCatalog.load(List.of(new MarketCatalog.SourceFile(
                    ResourceLocation.fromNamespaceAndPath("example", name(file)), 0, "example", json)));
            helper.assertValueEqual(loaded.problems(), List.of(), file.getFileName() + " has no problems");
            helper.assertValueEqual(loaded.entries().size(), json.getAsJsonObject().getAsJsonArray("entries").size(),
                    "every entry of " + file.getFileName() + " is listed");
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theExampleClassesLoadCleanly(GameTestHelper helper) {
        List<Path> classes = files("catalog/market_classes", ".json");
        helper.assertTrue(!classes.isEmpty(), "the example classes are there");
        for (Path file : classes) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("example", name(file));
            ItemClasses.Loaded loaded = ItemClasses.parse(Map.of(id, JsonParser.parseString(read(file))));
            helper.assertValueEqual(loaded.problems(), List.of(), file.getFileName() + " has no problems");
            helper.assertTrue(loaded.classes().containsKey(id), file.getFileName() + " loads as a class");
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theExampleServerConfigsAreValid(GameTestHelper helper) {
        List<Path> configs = files("server", ".toml");
        helper.assertTrue(configs.size() >= 2, "the example server configs are there: " + configs);
        for (Path file : configs) {
            UnmodifiableConfig toml = new TomlParser().parse(read(file));
            List<String> problems = new ArrayList<>();
            check("", toml, problems);
            helper.assertValueEqual(problems, List.of(), file.getFileName() + " sets only real options to allowed values");
        }
        helper.succeed();
    }

    private static void check(String prefix, UnmodifiableConfig config, List<String> problems) {
        for (UnmodifiableConfig.Entry entry : config.entrySet()) {
            String key = prefix + entry.getKey();
            Object value = entry.getValue();
            if (value instanceof UnmodifiableConfig section) {
                check(key + ".", section, problems);
                continue;
            }
            ModConfigSpec.ConfigValue<?> option = MarketConfig.OPTIONS.get(key);
            if (option == null) {
                problems.add(key + ": no such option");
                continue;
            }
            Object def = option.getDefault();
            if (def instanceof Long && value instanceof Integer i) {
                value = i.longValue();
            } else if (def instanceof Double && value instanceof Number n) {
                value = n.doubleValue();
            }
            if (!option.getSpec().test(value)) {
                problems.add(key + " = " + value + ": not allowed");
            }
        }
    }
}
