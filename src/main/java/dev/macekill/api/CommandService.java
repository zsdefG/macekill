package dev.macekill.api;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import java.util.ArrayList;
import java.util.List;

/**
 * Registration surface for the shared client command tree.
 *
 * <p>MaceKill owns {@code /mace} and always contributes {@code open}; consumer mods add their own
 * subcommands (for example {@code /mace aura ...}) and they appear in the same tree, with vanilla
 * Tab completion, without either mod knowing the other's command classes.</p>
 *
 * <p>Subcommands are client side only: Fabric's client command dispatcher cancels the packet
 * before {@code sendCommand} builds it, so nothing here ever reaches a server.</p>
 */
public final class CommandService {

    private final List<LiteralArgumentBuilder<FabricClientCommandSource>> subcommands = new ArrayList<>();

    /**
     * Adds a subcommand; a second registration with the same literal name replaces the first, so a
     * reload cannot produce a duplicate-node exception.
     */
    public synchronized void register(LiteralArgumentBuilder<FabricClientCommandSource> subcommand) {
        String name = subcommand.getLiteral();
        subcommands.removeIf(existing -> existing.getLiteral().equals(name));
        subcommands.add(subcommand);
    }

    public synchronized boolean isEmpty() {
        return subcommands.isEmpty();
    }

    public synchronized int size() {
        return subcommands.size();
    }

    /** Builds the {@code /mace} root with every registered subcommand attached. */
    public synchronized LiteralArgumentBuilder<FabricClientCommandSource> root() {
        LiteralArgumentBuilder<FabricClientCommandSource> root = ClientCommandManager.literal("mace");
        for (LiteralArgumentBuilder<FabricClientCommandSource> subcommand : subcommands) {
            root.then(subcommand);
        }
        return root;
    }
}
