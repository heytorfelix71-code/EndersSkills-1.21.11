package dev.enderskills.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.level.ServerPlayer;

import dev.enderskills.logic.Parties;

/**
 * /party (or /grupo): create, invite, accept, decline, leave, kick, promote, disband, list, chat, rename, friendlyfire.
 * /pc (or /gc) writes in the party chat. Open to every player (no operator rights needed).
 */
public final class PartyCommands {
	private PartyCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> d) {
		for (String root : new String[] {"party", "grupo"}) {
			d.register(tree(root));
		}
		for (String root : new String[] {"pc", "gc"}) {
			d.register(Commands.literal(root).then(Commands.argument("message", StringArgumentType.greedyString()).executes(c -> {
				Parties.chat(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "message"));
				return 1;
			})));
		}
	}

	private static LiteralArgumentBuilder<CommandSourceStack> tree(String root) {
		return Commands.literal(root)
				.then(Commands.literal("create").executes(c -> {
					Parties.create(c.getSource().getPlayerOrException(), "");
					return 1;
				}).then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> {
					Parties.create(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "name"));
					return 1;
				})))
				.then(Commands.literal("invite").then(Commands.argument("player", EntityArgument.player()).executes(c -> {
					Parties.invite(c.getSource().getPlayerOrException(), EntityArgument.getPlayer(c, "player"));
					return 1;
				})))
				.then(Commands.literal("accept").executes(c -> {
					Parties.accept(c.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("decline").executes(c -> {
					Parties.decline(c.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("leave").executes(c -> {
					Parties.leave(c.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("kick").then(member().executes(c -> {
					Parties.kick(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "member"));
					return 1;
				})))
				.then(Commands.literal("promote").then(member().executes(c -> {
					Parties.promote(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "member"));
					return 1;
				})))
				.then(Commands.literal("disband").executes(c -> {
					Parties.disband(c.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("rename").then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> {
					Parties.rename(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "name"));
					return 1;
				})))
				.then(Commands.literal("friendlyfire").then(Commands.argument("on", BoolArgumentType.bool()).executes(c -> {
					Parties.friendlyFire(c.getSource().getPlayerOrException(), BoolArgumentType.getBool(c, "on"));
					return 1;
				})))
				.then(Commands.literal("list").executes(c -> {
					Parties.list(c.getSource().getPlayerOrException());
					return 1;
				}))
				.then(Commands.literal("chat").then(Commands.argument("message", StringArgumentType.greedyString()).executes(c -> {
					Parties.chat(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "message"));
					return 1;
				})))
				.executes(c -> {
					Parties.list(c.getSource().getPlayerOrException());
					return 1;
				});
	}

	private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> member() {
		return Commands.argument("member", StringArgumentType.word()).suggests((c, b) -> {
			ServerPlayer p = c.getSource().getPlayer();
			return SharedSuggestionProvider.suggest(p == null ? java.util.List.<String>of() : Parties.memberNames(p), b);
		});
	}
}
