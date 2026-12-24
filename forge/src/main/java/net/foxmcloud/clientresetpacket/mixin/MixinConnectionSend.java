package net.foxmcloud.clientresetpacket.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.foxmcloud.clientresetpacket.ResetSendGuard;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.concurrent.GenericFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;

/**
 * Client-only (listed under "client" in mixins.clientresetpacket.json); the server relies on doSendPacket switching
 * protocols, so this must never apply there. See {@link ResetSendGuard} for why (issue #36).
 */
@Mixin(Connection.class)
public abstract class MixinConnectionSend implements ResetSendGuard.Holder {

	@Shadow private Channel channel;

	/** The channel Forge's handshake messages, including the reset packet, are sent on. */
	@Unique private static final ResourceLocation FML_HANDSHAKE = new ResourceLocation("fml", "handshake");

	/** Set by the reset, read and written on the Netty thread; volatile because the reset arms it from a handler. */
	@Unique private volatile boolean clientresetpacket$resetting;

	/** 1.18.2: set on the Netty thread when the reset packet arrives, before the render thread handles it. */
	@Unique private volatile boolean clientresetpacket$resetRequested;

	/** Set on the Netty thread once the channel has been seen in LOGIN while the guard is active. */
	@Unique private volatile boolean clientresetpacket$sawLogin;

	@Override
	public void clientresetpacket$setResetting(boolean resetting) {
		this.clientresetpacket$resetting = resetting;
	}

	@Override
	public boolean clientresetpacket$isResetting() {
		return this.clientresetpacket$resetting;
	}

	@Override
	public void clientresetpacket$setResetRequested(boolean requested) {
		this.clientresetpacket$resetRequested = requested;
	}

	@Override
	public boolean clientresetpacket$isResetRequested() {
		return this.clientresetpacket$resetRequested;
	}

	@Override
	public void clientresetpacket$setSawLogin(boolean sawLogin) {
		this.clientresetpacket$sawLogin = sawLogin;
	}

	@Override
	public boolean clientresetpacket$sawLogin() {
		return this.clientresetpacket$sawLogin;
	}

	/**
	 * Runs on the Netty thread for every decoded inbound packet, before it is handed to the packet listener (which
	 * on 1.18.2 moves it to the render thread). Spots the reset packet the moment it arrives, so PLAY packets the
	 * client sends afterwards are held back even though the reset itself only runs later on the render thread.
	 * {@code channelRead0} keeps its name in production (SRG), so no mapping is needed for this injection.
	 */
	@Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
			at = @At("HEAD"))
	private void clientresetpacket$noteResetPacket(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
		if (!(packet instanceof ClientboundCustomPayloadPacket payload)) {
			return;
		}
		// NetworkConstants.FML_HANDSHAKE_RESOURCE is not public, so compare against the same channel name.
		boolean handshakeChannel = FML_HANDSHAKE.equals(payload.getIdentifier());
		if (!handshakeChannel) {
			return;
		}
		// getData() returns a copy of the payload, so the normal handler still gets the packet intact. The copy is
		// released again here; the payload itself is only read by absolute index.
		FriendlyByteBuf data = payload.getData();
		try {
			boolean readable = data != null && data.isReadable();
			int firstByte = readable ? data.getUnsignedByte(data.readerIndex()) : -1;
			if (ResetSendGuard.isResetPayload(true, readable, firstByte)) {
				boolean play = this.channel.attr(Connection.ATTRIBUTE_PROTOCOL).get() == ConnectionProtocol.PLAY;
				ResetSendGuard.resetRequested(this, play);
			}
		}
		finally {
			if (data != null) {
				data.release();
			}
		}
	}

	/**
	 * Runs on the Netty thread, right before the packet is written. By then the live channel protocol is the truth,
	 * the two protocols passed in were read earlier on the calling thread and may be stale. A packet that was queued
	 * before the reset packet arrived is therefore judged here, at the moment it would be written.
	 */
	@Inject(method = "doSendPacket", at = @At("HEAD"), cancellable = true)
	private void clientresetpacket$dropStalePlayPacket(Packet<?> packet, GenericFutureListener<?> listener,
			ConnectionProtocol packetProtocol, ConnectionProtocol queuedProtocol, CallbackInfo ci) {
		if (!this.clientresetpacket$resetting && !this.clientresetpacket$resetRequested) {
			return;
		}
		ConnectionProtocol live = this.channel.attr(Connection.ATTRIBUTE_PROTOCOL).get();
		if (live == ConnectionProtocol.LOGIN) {
			this.clientresetpacket$sawLogin = true;
		}
		if (this.clientresetpacket$resetting
				&& ResetSendGuard.loginFinished(live == ConnectionProtocol.PLAY, this.clientresetpacket$sawLogin)) {
			// The new login finished: the guard has done its job.
			this.clientresetpacket$resetting = false;
			this.clientresetpacket$resetRequested = false;
			this.clientresetpacket$sawLogin = false;
			return;
		}
		boolean packetIsPlay = packetProtocol == ConnectionProtocol.PLAY;
		// Before the reset runs (1.18.2, render thread) the channel is still PLAY; afterwards it is LOGIN until the
		// new login is done. Either way a PLAY packet here belongs to the server the player is leaving.
		// Also covers the moment after the reset armed the guard but before it switched the protocol (still PLAY).
		boolean dropEarly = ResetSendGuard.shouldDropBeforeReset(
				this.clientresetpacket$resetRequested || this.clientresetpacket$resetting,
				packetIsPlay, live == ConnectionProtocol.PLAY && !this.clientresetpacket$sawLogin);
		boolean dropLate = ResetSendGuard.shouldDrop(this.clientresetpacket$resetting, packetIsPlay,
				live == ConnectionProtocol.LOGIN);
		if (dropEarly || dropLate) {
			// Same as the #36 guard: a dropped packet's send listener is not called, and auto-read is restored if
			// vanilla turned it off because the packet's protocol differed from the channel's.
			if (ResetSendGuard.mustRestoreAutoRead(packetProtocol != queuedProtocol)) {
				this.channel.config().setAutoRead(true);
			}
			ResetSendGuard.logDropped(packet);
			ci.cancel();
		}
	}

	/** Runs on the Netty thread when the channel closes; a closed connection must not keep any mark. */
	@Inject(method = "channelInactive", at = @At("HEAD"))
	private void clientresetpacket$clearOnClose(ChannelHandlerContext ctx, CallbackInfo ci) {
		ResetSendGuard.connectionClosed(this);
	}
}
