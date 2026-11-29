package dev.enderskills.logic;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.storage.LevelResource;

import dev.enderskills.EnderSkills;
import dev.enderskills.data.EsSettings;

/**
 * Parties (groups): a leader and members who fight on the same side. Members count as allies for every ability (heals, buffs,
 * invincibility), can't hurt each other unless friendly fire is on, and talk in a private party chat. Parties are saved with the
 * world (enderskills_parties.json), so they survive restarts and members that are offline.
 */
public final class Parties {
	/** A saved party (public fields so Gson can read and write it). */
	public static final class Party {
		public String id;
		public String leader;
		public String name = "";
		public boolean friendlyFire;
		/** Member UUID to last known name (the order is the order they joined). */
		public Map<String, String> members = new LinkedHashMap<>();
	}

	private record Invite(String party, UUID from, String fromName, long until) {
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final int NAME_MAX = 24;
	private static final Map<String, Party> PARTIES = new LinkedHashMap<>();
	private static final Map<UUID, String> OF = new HashMap<>();
	private static final Map<UUID, Invite> INVITES = new HashMap<>();
	private static MinecraftServer server;

	private Parties() {
	}

	// ------------------------------------------------------------------ lifecycle and saving

	public static void start(MinecraftServer s) {
		server = s;
		PARTIES.clear();
		OF.clear();
		INVITES.clear();
		Path f = file();
		if (f == null || !Files.exists(f)) {
			return;
		}
		try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
			Party[] list = GSON.fromJson(r, Party[].class);
			if (list == null) {
				return;
			}
			for (Party p : list) {
				if (p == null || p.id == null || p.members == null || p.members.isEmpty()) {
					continue;
				}
				p.members.keySet().removeIf(u -> parse(u) == null);
				if (p.members.isEmpty()) {
					continue;
				}
				if (p.leader == null || !p.members.containsKey(p.leader)) {
					p.leader = p.members.keySet().iterator().next();
				}
				p.name = clean(p.name);
				PARTIES.put(p.id, p);
				for (String u : p.members.keySet()) {
					OF.put(parse(u), p.id);
				}
			}
		} catch (IOException | RuntimeException e) {
			EnderSkills.LOGGER.warn("Could not read the saved parties: {}", e.toString());
		}
	}

	public static void stop() {
		save();
		PARTIES.clear();
		OF.clear();
		INVITES.clear();
		server = null;
	}

	private static Path file() {
		return server == null ? null : server.getWorldPath(LevelResource.ROOT).resolve("enderskills_parties.json");
	}

	private static void save() {
		Path f = file();
		if (f == null) {
			return;
		}
		try {
			Files.writeString(f, GSON.toJson(new ArrayList<>(PARTIES.values())), StandardCharsets.UTF_8);
		} catch (IOException e) {
			EnderSkills.LOGGER.warn("Could not save the parties: {}", e.toString());
		}
	}

	private static UUID parse(String s) {
		try {
			return UUID.fromString(s);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** A name with only visible characters, at most 24 long. */
	private static String clean(String raw) {
		if (raw == null) {
			return "";
		}
		String s = raw.replaceAll("\\p{Cntrl}", "").replace('§', ' ').trim();
		return s.length() > NAME_MAX ? s.substring(0, NAME_MAX).trim() : s;
	}

	// ------------------------------------------------------------------ queries

	public static boolean enabled() {
		return EsSettings.get().partyEnabled;
	}

	public static Party of(UUID player) {
		String id = OF.get(player);
		return id == null ? null : PARTIES.get(id);
	}

	/** True when both are players of the same party. */
	public static boolean same(Entity a, Entity b) {
		if (a == null || b == null || !enabled()) {
			return false;
		}
		String x = OF.get(a.getUUID());
		return x != null && a != b && x.equals(OF.get(b.getUUID()));
	}

	public static List<ServerPlayer> online(Party party) {
		List<ServerPlayer> list = new ArrayList<>();
		if (server == null || party == null) {
			return list;
		}
		for (String u : party.members.keySet()) {
			UUID id = parse(u);
			ServerPlayer p = id == null ? null : server.getPlayerList().getPlayer(id);
			if (p != null) {
				list.add(p);
			}
		}
		return list;
	}

	public static List<String> memberNames(ServerPlayer p) {
		Party party = of(p.getUUID());
		return party == null ? List.of() : new ArrayList<>(party.members.values());
	}

	/** True when this hit is one party member hurting another with friendly fire off (the hit is cancelled). */
	public static boolean blocksDamage(LivingEntity victim, DamageSource source) {
		if (!enabled() || !(victim instanceof ServerPlayer) || !(source.getEntity() instanceof ServerPlayer attacker) || attacker == victim) {
			return false;
		}
		Party party = of(victim.getUUID());
		return party != null && !party.friendlyFire && same(attacker, victim);
	}

	/** The party name to show: its own name, or "Party of (leader)". */
	private static Component label(Party party) {
		if (!party.name.isEmpty()) {
			return Component.literal(party.name);
		}
		return Component.translatable("enderskills.party.default_name", party.members.getOrDefault(party.leader, "?"));
	}

	// ------------------------------------------------------------------ messages

	private static Component good(String key, Object... args) {
		return Component.translatable("enderskills.party." + key, args).withStyle(ChatFormatting.GREEN);
	}

	private static Component bad(String key, Object... args) {
		return Component.translatable("enderskills.party." + key, args).withStyle(ChatFormatting.RED);
	}

	private static Component info(String key, Object... args) {
		return Component.translatable("enderskills.party." + key, args).withStyle(ChatFormatting.AQUA);
	}

	private static void tell(ServerPlayer p, Component c) {
		p.sendSystemMessage(c);
	}

	private static void tellAll(Party party, Component c, ServerPlayer except) {
		for (ServerPlayer m : online(party)) {
			if (m != except) {
				tell(m, c);
			}
		}
	}

	private static String nameOf(ServerPlayer p) {
		return p.getName().getString();
	}

	private static UUID find(Party party, String name) {
		for (Map.Entry<String, String> e : party.members.entrySet()) {
			if (e.getValue().equalsIgnoreCase(name)) {
				return parse(e.getKey());
			}
		}
		return null;
	}

	private static boolean leaderOnly(ServerPlayer p, Party party) {
		if (party == null) {
			tell(p, bad("not_in"));
			return false;
		}
		if (!party.leader.equals(p.getUUID().toString())) {
			tell(p, bad("not_leader"));
			return false;
		}
		return true;
	}

	private static boolean allowed(ServerPlayer p) {
		if (!enabled()) {
			tell(p, bad("disabled"));
			return false;
		}
		return true;
	}

	// ------------------------------------------------------------------ commands

	public static void create(ServerPlayer p, String name) {
		if (!allowed(p)) {
			return;
		}
		if (of(p.getUUID()) != null) {
			tell(p, bad("already_in"));
			return;
		}
		Party party = new Party();
		party.id = UUID.randomUUID().toString();
		party.leader = p.getUUID().toString();
		party.name = clean(name);
		party.friendlyFire = EsSettings.get().partyFriendlyFire;
		party.members.put(party.leader, nameOf(p));
		PARTIES.put(party.id, party);
		OF.put(p.getUUID(), party.id);
		save();
		tell(p, good("created", label(party)));
	}

	public static void invite(ServerPlayer leader, ServerPlayer target) {
		if (!allowed(leader)) {
			return;
		}
		Party party = of(leader.getUUID());
		if (party == null) { // inviting without a party starts one
			create(leader, "");
			party = of(leader.getUUID());
			if (party == null) {
				return;
			}
		}
		if (!leaderOnly(leader, party)) {
			return;
		}
		if (target == leader) {
			tell(leader, bad("self"));
			return;
		}
		if (of(target.getUUID()) != null) {
			tell(leader, bad("target_in_party", nameOf(target)));
			return;
		}
		if (party.members.size() >= Math.max(2, EsSettings.get().partyMaxSize)) {
			tell(leader, bad("full", Math.max(2, EsSettings.get().partyMaxSize)));
			return;
		}
		long until = System.currentTimeMillis() + Math.max(5, EsSettings.get().partyInviteSeconds) * 1000L;
		INVITES.put(target.getUUID(), new Invite(party.id, leader.getUUID(), nameOf(leader), until));
		tell(leader, good("invite_sent", nameOf(target)));
		tell(target, info("invite_received", nameOf(leader), label(party), Math.max(5, EsSettings.get().partyInviteSeconds)));
	}

	public static void accept(ServerPlayer p) {
		if (!allowed(p)) {
			return;
		}
		Invite inv = INVITES.remove(p.getUUID());
		if (inv == null || inv.until() < System.currentTimeMillis()) {
			tell(p, bad("no_invite"));
			return;
		}
		Party party = PARTIES.get(inv.party());
		if (party == null) {
			tell(p, bad("no_invite"));
			return;
		}
		if (of(p.getUUID()) != null) {
			tell(p, bad("already_in"));
			return;
		}
		if (party.members.size() >= Math.max(2, EsSettings.get().partyMaxSize)) {
			tell(p, bad("full", Math.max(2, EsSettings.get().partyMaxSize)));
			return;
		}
		party.members.put(p.getUUID().toString(), nameOf(p));
		OF.put(p.getUUID(), party.id);
		save();
		tellAll(party, good("joined", nameOf(p)), p);
		tell(p, good("you_joined", label(party)));
	}

	public static void decline(ServerPlayer p) {
		Invite inv = INVITES.remove(p.getUUID());
		if (inv == null) {
			tell(p, bad("no_invite"));
			return;
		}
		tell(p, info("declined"));
		ServerPlayer from = server == null ? null : server.getPlayerList().getPlayer(inv.from());
		if (from != null) {
			tell(from, info("declined_by", nameOf(p)));
		}
	}

	public static void leave(ServerPlayer p) {
		Party party = of(p.getUUID());
		if (party == null) {
			tell(p, bad("not_in"));
			return;
		}
		remove(party, p.getUUID(), nameOf(p));
		tell(p, info("you_left"));
	}

	private static void remove(Party party, UUID id, String name) {
		party.members.remove(id.toString());
		OF.remove(id);
		if (party.members.isEmpty()) {
			PARTIES.remove(party.id);
			save();
			return;
		}
		if (party.leader.equals(id.toString())) {
			String next = firstOnline(party, id);
			party.leader = next != null ? next : party.members.keySet().iterator().next();
			tellAll(party, info("new_leader", party.members.get(party.leader)), null);
		}
		tellAll(party, info("left", name), null);
		save();
	}

	private static String firstOnline(Party party, UUID except) {
		for (ServerPlayer m : online(party)) {
			if (!m.getUUID().equals(except)) {
				return m.getUUID().toString();
			}
		}
		return null;
	}

	public static void kick(ServerPlayer leader, String name) {
		Party party = of(leader.getUUID());
		if (!leaderOnly(leader, party)) {
			return;
		}
		UUID id = find(party, name);
		if (id == null) {
			tell(leader, bad("no_member", name));
			return;
		}
		if (id.equals(leader.getUUID())) {
			tell(leader, bad("self"));
			return;
		}
		String shown = party.members.get(id.toString());
		ServerPlayer target = server == null ? null : server.getPlayerList().getPlayer(id);
		party.members.remove(id.toString());
		OF.remove(id);
		save();
		if (target != null) {
			tell(target, bad("kicked_you"));
		}
		tellAll(party, info("kicked", shown), null);
	}

	public static void promote(ServerPlayer leader, String name) {
		Party party = of(leader.getUUID());
		if (!leaderOnly(leader, party)) {
			return;
		}
		UUID id = find(party, name);
		if (id == null) {
			tell(leader, bad("no_member", name));
			return;
		}
		if (id.equals(leader.getUUID())) {
			tell(leader, bad("self"));
			return;
		}
		party.leader = id.toString();
		save();
		tellAll(party, info("new_leader", party.members.get(party.leader)), null);
	}

	public static void disband(ServerPlayer leader) {
		Party party = of(leader.getUUID());
		if (!leaderOnly(leader, party)) {
			return;
		}
		tellAll(party, info("disbanded"), null);
		for (String u : party.members.keySet()) {
			UUID id = parse(u);
			if (id != null) {
				OF.remove(id);
			}
		}
		PARTIES.remove(party.id);
		save();
	}

	public static void rename(ServerPlayer leader, String name) {
		Party party = of(leader.getUUID());
		if (!leaderOnly(leader, party)) {
			return;
		}
		party.name = clean(name);
		save();
		tellAll(party, info("renamed", label(party)), null);
	}

	public static void friendlyFire(ServerPlayer leader, boolean on) {
		Party party = of(leader.getUUID());
		if (!leaderOnly(leader, party)) {
			return;
		}
		party.friendlyFire = on;
		save();
		tellAll(party, info(on ? "ff_on" : "ff_off"), null);
	}

	public static void list(ServerPlayer p) {
		Party party = of(p.getUUID());
		if (party == null) {
			tell(p, bad("not_in"));
			return;
		}
		tell(p, info("list_header", label(party), party.members.size(), Math.max(2, EsSettings.get().partyMaxSize),
				Component.translatable("enderskills.party." + (party.friendlyFire ? "ff_state_on" : "ff_state_off"))));
		for (Map.Entry<String, String> e : party.members.entrySet()) {
			UUID id = parse(e.getKey());
			ServerPlayer m = id == null || server == null ? null : server.getPlayerList().getPlayer(id);
			String star = e.getKey().equals(party.leader) ? "★ " : "  ";
			Component line = m == null
					? Component.literal(star + e.getValue() + " ").withStyle(ChatFormatting.GRAY)
							.append(Component.translatable("enderskills.party.offline").withStyle(ChatFormatting.DARK_GRAY))
					: Component.literal(star + e.getValue() + " ").withStyle(ChatFormatting.WHITE)
							.append(Component.literal(String.format(Locale.ROOT, "%.0f/%.0f ❤", m.getHealth(), m.getMaxHealth())).withStyle(ChatFormatting.RED));
			tell(p, line);
		}
	}

	public static void chat(ServerPlayer p, String message) {
		Party party = of(p.getUUID());
		if (party == null) {
			tell(p, bad("not_in"));
			return;
		}
		String text = message == null ? "" : message.replaceAll("\\p{Cntrl}", " ").trim();
		if (text.isEmpty()) {
			return;
		}
		if (text.length() > 256) {
			text = text.substring(0, 256);
		}
		Component line = Component.literal("[").append(label(party)).append("] ").append(nameOf(p)).append(": ").append(Component.literal(text))
				.withStyle(ChatFormatting.AQUA);
		tellAll(party, line, null);
	}

	// ------------------------------------------------------------------ connection events

	public static void onJoin(ServerPlayer p) {
		Party party = of(p.getUUID());
		if (party == null) {
			return;
		}
		String known = party.members.get(p.getUUID().toString());
		if (known == null || !known.equals(nameOf(p))) {
			party.members.put(p.getUUID().toString(), nameOf(p)); // renamed account
			save();
		}
		tell(p, info("you_are_in", label(party)));
		tellAll(party, info("online", nameOf(p)), p);
	}

	public static void onLeave(ServerPlayer p) {
		INVITES.remove(p.getUUID());
		Party party = of(p.getUUID());
		if (party == null) {
			return;
		}
		tellAll(party, info("offline_now", nameOf(p)), p);
		if (party.leader.equals(p.getUUID().toString())) {
			String next = firstOnline(party, p.getUUID());
			if (next != null) { // the leader went away: the next online member leads
				party.leader = next;
				tellAll(party, info("new_leader", party.members.get(next)), p);
				save();
			}
		}
	}
}
