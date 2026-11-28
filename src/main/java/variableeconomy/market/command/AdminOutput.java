package variableeconomy.market.command;

import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import variableeconomy.market.service.admin.AdminViews.AdminResult;

/** Prints what {@link variableeconomy.market.service.admin.MarketAdmin} answered. */
final class AdminOutput {
    private AdminOutput() {
    }

    /** A change is told to the other operators too, as vanilla's admin commands are; a refusal only to the sender. */
    static int result(CommandContext<CommandSourceStack> ctx, AdminResult result) {
        if (!result.ok()) {
            ctx.getSource().sendFailure(Component.literal(result.message()));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(result.message()), true);
        result.warnings().forEach(warning -> ctx.getSource().sendSuccess(() -> Component.literal("  Warning: " + warning), false));
        return 1;
    }
}
