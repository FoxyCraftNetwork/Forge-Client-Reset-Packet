package gg.chaldea.client.reset.packet.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import gg.chaldea.client.reset.packet.ResetSendGuard;
import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;

/**
 * Client-only (listed under "client" in mixins.clientresetpacket.json); the server relies on doSendPacket switching
 * protocols, so this must never apply there. See {@link ResetSendGuard} for why (issue #36).
 */
@Mixin(Connection.class)
public abstract class MixinConnectionSend implements ResetSendGuard.Holder {

	@Shadow private Channel channel;

	/** Set by the reset, read and written on the Netty thread; volatile because the reset arms it from a handler. */
	@Unique private volatile boolean clientresetpacket$resetting;

	@Override
	public void clientresetpacket$setResetting(boolean resetting) {
		this.clientresetpacket$resetting = resetting;
	}

	@Override
	public boolean clientresetpacket$isResetting() {
		return this.clientresetpacket$resetting;
	}

	/**
	 * Runs on the Netty thread, right before the packet is written. By then the live channel protocol is the truth,
	 * the two protocols passed in were read earlier on the calling thread and may be stale.
	 */
	@Inject(method = "doSendPacket", at = @At("HEAD"), cancellable = true)
	private void clientresetpacket$dropStalePlayPacket(Packet<?> packet, @Nullable PacketSendListener listener,
			ConnectionProtocol packetProtocol, ConnectionProtocol queuedProtocol, CallbackInfo ci) {
		if (!this.clientresetpacket$resetting) {
			return;
		}
		ConnectionProtocol live = this.channel.attr(Connection.ATTRIBUTE_PROTOCOL).get();
		if (live == ConnectionProtocol.PLAY) {
			// The new login finished: the guard has done its job.
			this.clientresetpacket$resetting = false;
			return;
		}
		if (ResetSendGuard.shouldDrop(true, packetProtocol == ConnectionProtocol.PLAY, live == ConnectionProtocol.LOGIN)) {
			if (ResetSendGuard.mustRestoreAutoRead(packetProtocol != queuedProtocol)) {
				this.channel.config().setAutoRead(true);
			}
			ResetSendGuard.logDropped(packet);
			ci.cancel();
		}
	}
}
