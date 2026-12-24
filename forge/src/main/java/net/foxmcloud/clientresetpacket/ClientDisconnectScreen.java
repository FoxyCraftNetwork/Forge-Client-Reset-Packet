package net.foxmcloud.clientresetpacket;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Fixes issue #37. {@code Connection#disconnect} is called from the Netty thread (login-phase kicks, failed sends,
 * a failed reset), but screens may only be opened on the render thread; doing it elsewhere crashes the client with
 * "RenderSystem called from wrong thread". The mixin now only closes the channel on the calling thread, exactly as
 * before, and hands the screen change to this class, which always runs it on the render thread.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientDisconnectScreen {

	private ClientDisconnectScreen() {
	}

	/** Safe from any thread: shows the disconnect reason if the client is still on the reset's "Negotiating" screen. */
	public static void showIfNegotiating(Component reason) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.isSameThread()) {
			open(mc, reason);
		} else {
			mc.execute(() -> open(mc, reason));
		}
	}

	/** Render thread only. The screen is checked here, not when disconnect was called, because it may have changed since. */
	private static void open(Minecraft mc, Component reason) {
		if (mc.screen instanceof GenericDirtMessageScreen dirtMessageScreen
				&& dirtMessageScreen.getTitle() instanceof TranslatableComponent translatable
				&& translatable.getKey().equals("connect.negotiating")) {
			mc.setScreen(new DisconnectedScreen(new JoinMultiplayerScreen(new TitleScreen()), new TextComponent(""), reason));
		}
	}
}
