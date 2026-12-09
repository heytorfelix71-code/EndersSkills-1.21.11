package dev.enderskills.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.BlockRenderLayerMap;

import dev.enderskills.network.EsNetwork;
import dev.enderskills.registry.ModContent;

public final class EnderSkillsClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.OpenAltar.TYPE, (payload, context) ->
				Minecraft.getInstance().setScreen(new AltarScreen(payload)));
		ClientAbilities.init();
		net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry.register(ModContent.SHADOW,
				net.minecraft.client.renderer.entity.NoopRenderer::new); // drawn by ShapeRenderer as a copy of the owner
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.PortalList.TYPE, (payload, context) -> PortalScreen.receive(payload));
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.VfxShape.TYPE, (payload, context) -> ShapeRenderer.add(payload));
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.HoleBlocks.TYPE, (payload, context) -> dev.enderskills.client.fx.HoleBlocksClient.receive(payload));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			dev.enderskills.logic.Watchdog.clientTick(mc.isPaused(), mc.level != null && mc.getOverlay() == null);
			dev.enderskills.client.remote.RemoteWorldClient.clientTick();
			dev.enderskills.logic.Quality.clientTick();
		});
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(dev.enderskills.client.fx.HoleBlocksClient::tick);
		// Leaving a world: the connection reports it from a NETWORK thread (Netty), where nothing of the screen may be touched: freeing the
		// remote world's renderer there (and the portal pictures) closed Sodium/Voxy's native buffers while the game was still drawing, and the
		// game died silently on "save and quit" (1.81.1). Everything is cleaned on the game's own thread.
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
			dev.enderskills.client.fx.HoleBlocksClient.reset();
			dev.enderskills.client.fx.PortalWindowClient.reset();
			dev.enderskills.client.remote.RemoteWorldClient.reset();
			dev.enderskills.client.fx.LivePortals.reset();
			dev.enderskills.client.fx.OriginalFx.reset();
			ShapeRenderer.reset();
			ClientAbilities.reset();
		}));
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.SkillFx.TYPE, (payload, context) -> dev.enderskills.client.fx.OriginalFx.add(payload));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(dev.enderskills.client.fx.OriginalFx::tick);
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(dev.enderskills.client.fx.PortalWindowClient::tick);
		ClientPlayNetworking.registerGlobalReceiver(dev.enderskills.network.WindowPayloads.Image.TYPE, (payload, context) -> dev.enderskills.client.fx.PortalWindowClient.receive(payload));
		net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.AFTER_ENTITIES.register(dev.enderskills.client.fx.OriginalFx::render);
		ClientPlayNetworking.registerGlobalReceiver(dev.enderskills.network.RemotePayloads.Open.TYPE,
				(payload, context) -> dev.enderskills.client.remote.RemoteWorldClient.open(payload));
		ClientPlayNetworking.registerGlobalReceiver(dev.enderskills.network.RemotePayloads.Chunk.TYPE,
				(payload, context) -> dev.enderskills.client.remote.RemoteWorldClient.chunk(payload));
		ClientPlayNetworking.registerGlobalReceiver(dev.enderskills.network.RemotePayloads.Close.TYPE,
				(payload, context) -> dev.enderskills.client.remote.RemoteWorldClient.close(payload));
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.PortalLink.TYPE, (payload, context) -> dev.enderskills.client.fx.LivePortals.receive(payload));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(ShapeRenderer::tick);
		net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.AFTER_ENTITIES.register(ShapeRenderer::render);
		ClientPlayNetworking.registerGlobalReceiver(EsNetwork.AbilitySync.TYPE, (payload, context) -> ClientAbilities.apply(payload));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(CrosshairAim::tick); // before the keys: the aim reaches the server first
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(ClientAbilities::tick);
		net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementBefore(
				net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.CHAT, dev.enderskills.EnderSkills.id("abilities"),
				ClientAbilities::render);
		net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementBefore(
				net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.MISC_OVERLAYS, dev.enderskills.EnderSkills.id("portal_hud"),
				dev.enderskills.client.fx.PortalHud::render);
		net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementBefore(
				net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.MISC_OVERLAYS, dev.enderskills.EnderSkills.id("status_overlay"),
				ClientAbilities::overlay);
		net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementBefore(
				net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.CHAT, dev.enderskills.EnderSkills.id("group_label"),
				ClientAbilities::groupLabel);
		BlockRenderLayerMap.putBlock(ModContent.CRYSTAL, ChunkSectionLayer.TRANSLUCENT);
		BlockRenderLayerMap.putBlock(ModContent.BLACK_FIRE, ChunkSectionLayer.CUTOUT);
		BlockRenderLayerMap.putBlock(ModContent.BLOOD, ChunkSectionLayer.TRANSLUCENT);
		BlockRenderLayerMap.putBlocks(ChunkSectionLayer.CUTOUT, ModContent.OAK_ALTAR, ModContent.SPRUCE_ALTAR, ModContent.BIRCH_ALTAR,
				ModContent.JUNGLE_ALTAR, ModContent.ACACIA_ALTAR, ModContent.DARK_OAK_ALTAR, ModContent.ULTIMATE_ALTAR);
	}
}
